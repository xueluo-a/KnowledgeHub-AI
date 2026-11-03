package com.knowledgehub.common.ratelimit;

import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 令牌桶的计数语义测试（真实 Redis + 真实 Lua 脚本）。
 *
 * 这个类回答的是"到底放行了几次、什么时候恢复"，所以断言用精确数字而不是
 * "没抛异常"。精确数字的前提是 refill 配得极小（0.0001/秒），
 * 使得一次测试内的补充量可以忽略——如果不这么配，
 * 断言的期望值就依赖执行速度，测试会变成偶发失败。
 *
 * 恢复能力的用例反过来：refill 配成 1/秒，睡 1.1 秒必须重新拿到令牌。
 * 这两类用例不能合并到同一个规则上，因为 rate 是规则的属性。
 */
@SpringBootTest(properties = {
        "knowledgehub.rate-limit.enabled=true"
})
class TokenBucketRateLimiterIntegrationTest extends IntegrationTestSupport {

    @Autowired
    private TokenBucketRateLimiter rateLimiter;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @BeforeEach
    void clearRedis() {
        Set<String> keys = redisTemplate.keys("kh:*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }

    @Test
    @DisplayName("容量 3：前 3 次放行、第 4 次拒绝，且给出等待时间")
    void capacityIsEnforcedExactly() {
        RateLimitRule rule = rule("burst", 3, 0.0001);

        assertThat(rateLimiter.tryAcquire(rule, "u:1").allowed()).as("第 1 次").isTrue();
        RateLimitDecision second = rateLimiter.tryAcquire(rule, "u:1");
        assertThat(second.allowed()).as("第 2 次").isTrue();
        // 剩余令牌要往下走，这是"桶真的在被消耗"的证据（而不是每次都重新数一遍）
        assertThat(second.remaining()).isEqualTo(1L);
        assertThat(rateLimiter.tryAcquire(rule, "u:1").allowed()).as("第 3 次").isTrue();

        RateLimitDecision denied = rateLimiter.tryAcquire(rule, "u:1");
        assertThat(denied.allowed()).as("第 4 次必须被拒").isFalse();
        assertThat(denied.remaining()).isZero();
        // refill 0.0001/秒 → 补满 1 个令牌要 10000 秒，等待时间必然是正数且很大
        assertThat(denied.retryAfterMillis()).isPositive();
    }

    @Test
    @DisplayName("不同身份互不影响：A 用完额度不影响 B")
    void bucketsAreIsolatedPerIdentity() {
        RateLimitRule rule = rule("isolated", 1, 0.0001);

        assertThat(rateLimiter.tryAcquire(rule, "u:1").allowed()).isTrue();
        assertThat(rateLimiter.tryAcquire(rule, "u:1").allowed()).isFalse();
        assertThat(rateLimiter.tryAcquire(rule, "u:2").allowed())
                .as("另一个用户的桶必须是满的").isTrue();
    }

    @Test
    @DisplayName("按时间恢复：refill 1/秒，等 1.1 秒后重新拿到令牌")
    void tokensAreRefilledOverTime() throws InterruptedException {
        RateLimitRule rule = rule("refill", 1, 1.0);

        assertThat(rateLimiter.tryAcquire(rule, "u:9").allowed()).isTrue();
        assertThat(rateLimiter.tryAcquire(rule, "u:9").allowed()).isFalse();

        // 1200ms 而不是 1000ms：Lettuce 往返、Redis 取整都可能吃掉几十毫秒，
        // 卡在边界上会做出一个"偶尔红"的测试
        Thread.sleep(1200L);

        assertThat(rateLimiter.tryAcquire(rule, "u:9").allowed())
                .as("等待超过补充周期后必须恢复").isTrue();
    }

    @Test
    @DisplayName("不同规则用不同的桶：问答的额度耗尽不影响检索")
    void bucketsAreIsolatedPerRule() {
        RateLimitRule chat = rule("chat", 1, 0.0001);
        RateLimitRule retrieval = rule("retrieval", 1, 0.0001);

        assertThat(rateLimiter.tryAcquire(chat, "u:5").allowed()).isTrue();
        assertThat(rateLimiter.tryAcquire(chat, "u:5").allowed()).isFalse();
        assertThat(rateLimiter.tryAcquire(retrieval, "u:5").allowed())
                .as("同一用户在不同规则下应有独立额度").isTrue();
    }

    @Test
    @DisplayName("桶的 key 带 ttl，空闲用户不会永久占用内存")
    void bucketKeyHasExpiry() {
        RateLimitRule rule = rule("ttl-check", 5, 0.0001);

        rateLimiter.tryAcquire(rule, "u:77");

        Long ttlMillis = redisTemplate.getExpire("kh:rl:ttl-check:u:77",
                java.util.concurrent.TimeUnit.MILLISECONDS);
        assertThat(ttlMillis).isNotNull();
        // -1 表示没有设置过期时间（那会是内存泄漏），-2 表示 key 不存在
        assertThat(ttlMillis).isGreaterThan(0L);
    }

    private static RateLimitRule rule(String name, int capacity, double refillPerSecond) {
        RateLimitRule rule = new RateLimitRule();
        rule.setName(name);
        rule.setScope(RateLimitScope.USER);
        rule.setCapacity(capacity);
        rule.setRefillPerSecond(refillPerSecond);
        return rule;
    }
}
