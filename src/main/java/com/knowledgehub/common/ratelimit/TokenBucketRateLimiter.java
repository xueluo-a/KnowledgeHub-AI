package com.knowledgehub.common.ratelimit;

import com.knowledgehub.common.redis.RedisKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 基于 Redis + Lua 的令牌桶限流器。
 *
 * 为什么不把"读令牌数、补令牌、扣减、写回"写在 Java 里：
 *   这四步之间没有任何隔离。两个并发请求会读到同一个令牌数、分别判断"够用"、
 *   分别扣减，最终放行次数超过容量——限流在最需要它的高并发场景下失效。
 *   Redis 执行 Lua 时是单线程原子的，整段逻辑不可被打断。
 *
 * 为什么不用 Redis 的 INCR + EXPIRE 做固定窗口（最简单的做法）：
 *   见 token_bucket.lua 顶部注释：临界点双倍突发、无法表达突发容量。
 *   还有一个运维差异：固定窗口的 key 必须整窗口存活，
 *   而令牌桶的 key 可以按"最后一次请求 + ttl"回收，空闲用户不占内存。
 *
 * 为什么 TTL 取"漏满一次所需时间的两倍"，且不低于 60 秒：
 *   令牌桶的状态在"桶漏满"之后就等价于不存在（下次访问会以满桶初始化）。
 *   所以理论上 TTL 只需要 ≈ capacity / refill 秒。
 *   取两倍是为了容错（时钟回拨、脚本里取整造成的误差），
 *   而 60 秒的下限是给"极小速率"的规则兜底：refill=0.001 时漏满要 1000 分钟，
 *   直接按它设 TTL 会让 key 长期驻留。60 秒足够覆盖秒级请求模式，
 *   偶尔多一次"满桶重置"对限流精度的影响可以忽略——
 *   这一点是本实现的已知误差，写在这里而不是藏起来。
 */
@Component
public class TokenBucketRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(TokenBucketRateLimiter.class);

    /** 每次消耗一个令牌：本项目的限流粒度是"一次请求"，没有按权重计费的接口。 */
    private static final String COST_ONE = "1";

    private static final long MIN_TTL_MILLIS = 60_000L;

    private final StringRedisTemplate redisTemplate;
    private final RedisScript<List> tokenBucketScript;

    public TokenBucketRateLimiter(
            StringRedisTemplate redisTemplate,
            RedisScript<List> tokenBucketScript) {
        this.redisTemplate = redisTemplate;
        this.tokenBucketScript = tokenBucketScript;
    }

    public RateLimitDecision tryAcquire(RateLimitRule rule, String identity) {
        String key = RedisKeys.rateLimit(rule.getName(), identity);
        try {
            List<?> result = redisTemplate.execute(
                    tokenBucketScript,
                    List.of(key),
                    String.valueOf(rule.getCapacity()),
                    String.valueOf(rule.getRefillPerSecond()),
                    COST_ONE,
                    String.valueOf(bucketTtlMillis(rule)));

            if (result == null || result.size() < 3) {
                // 脚本被改坏（返回值个数变了）时会走到这里。放行而不是拒绝：
                // 限流器自身的 bug 不该把所有用户挡在门外，但必须留下明显的痕迹——
                // 这条 warn 出现就说明 lua 与 Java 侧的约定不一致了。
                log.warn("token bucket script returned unexpected result: key={}, result={}",
                        key, result);
                return RateLimitDecision.degradedAllow();
            }

            long allowed = toLong(result.get(0));
            long remaining = toLong(result.get(1));
            long retryAfterMillis = toLong(result.get(2));

            return allowed == 1L
                    ? RateLimitDecision.allow(remaining)
                    : RateLimitDecision.deny(retryAfterMillis);

        } catch (DataAccessException e) {
            // Redis 不可用 → 放行并标记降级。这个取舍的理由：
            //   限流的目的是"保护系统不被打爆"，而不是"决定谁能用系统"。
            //   Redis 挂掉时如果拒绝所有请求，等于让一个辅助组件的故障
            //   直接变成全站不可用——用保护机制制造了更大的故障。
            //   代价：Redis 不可用期间限流失效，需要靠 /actuator/health 的 redis
            //   指标报警来暴露，而不是靠限流拒绝率。这一点写在文档的注意点里。
            log.warn("rate limit unavailable, request passes through: key={}, reason={}",
                    key, e.toString());
            return RateLimitDecision.degradedAllow();
        }
    }

    private static long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException e) {
                return 0L;
            }
        }
        return 0L;
    }

    /**
     * 桶在"最后一次请求 + ttl"之后过期。见类注释关于两倍与 60 秒下限的说明。
     */
    private static long bucketTtlMillis(RateLimitRule rule) {
        double refillPerSecond = rule.getRefillPerSecond();
        if (refillPerSecond <= 0) {
            // 配置校验（@DecimalMin）已经拦住了这种情况，这里是防御：
            // 真出现 0 时按最小 TTL 处理，而不是让 key 永不过期把 Redis 撑满。
            return MIN_TTL_MILLIS;
        }
        double fullRefillMillis = rule.getCapacity() / refillPerSecond * 1000.0;
        long ttl = (long) Math.ceil(fullRefillMillis * 2.0);
        return Math.max(MIN_TTL_MILLIS, ttl);
    }
}
