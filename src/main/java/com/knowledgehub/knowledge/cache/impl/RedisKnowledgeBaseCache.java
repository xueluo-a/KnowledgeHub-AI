package com.knowledgehub.knowledge.cache.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.knowledgehub.common.cache.CacheLookup;
import com.knowledgehub.common.redis.RedisKeys;
import com.knowledgehub.knowledge.cache.KbCacheEntry;
import com.knowledgehub.knowledge.cache.KnowledgeBaseCache;
import com.knowledgehub.knowledge.config.KbCacheProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于 Redis 的知识库基础信息缓存（Cache-Aside 的读写两端）。
 *
 * 三个决定本类行为的关键取舍：
 *
 * 1) 缓存故障一律"降级为未命中"，不向上抛异常。
 *    Redis 挂了、超时了、网络抖了，正确的表现是"这次慢一点、查数据库"，
 *    而不是"整个知识库接口 500"。缓存是可选的加速层，它的可用性不应该
 *    低于它所保护的系统——反过来让缓存成为新的单点，是把优化做成了故障源。
 *    代价：Redis 长时间不可用时，数据库会承担全部读流量，
 *    这时真正该做的是让健康检查（/actuator/health 的 redis 项）报警，
 *    而不是靠缓存调用失败来发现问题。
 *    对比另一种选择（fail-fast：Redis 不可用就拒绝服务）：适用于"缓存里存的是
 *    唯一数据源"的场景（比如把它当数据库用），本项目不是。
 *
 * 2) 空值用一个哨兵字符串表示，而不是存 JSON 的 null。
 *    存 "null" 与"这个 key 不存在"在 redis-cli 里看起来几乎一样，
 *    排查时无法区分"写了空值"和"根本没写"。用醒目的哨兵串
 *    （__kh_null__）让 GET 的结果自解释。
 *
 * 3) 序列化用 JSON 而不是 JDK 序列化。
 *    JDK 序列化的值在 redis-cli 里是二进制乱码，且绑定类的 serialVersionUID：
 *    给 KbCacheEntry 加一个字段，旧值反序列化直接抛异常，
 *    而这个异常发生在"读缓存"路径上——按第 1 条会被降级成未命中，
 *    于是表现为"缓存命中率突然掉到 0 且没有任何报错"，极难定位。
 *    JSON 遇到不认识的字段忽略、缺字段给 null，是向前兼容的。
 */
@Component
public class RedisKnowledgeBaseCache implements KnowledgeBaseCache {

    private static final Logger log = LoggerFactory.getLogger(RedisKnowledgeBaseCache.class);

    /** 空值哨兵。选一个不可能与正常 JSON 相同的串。 */
    private static final String NULL_SENTINEL = "__kh_null__";

    /** 缓存故障日志的最小间隔：Redis 挂掉时每次请求都会走异常分支，不打限流会把磁盘写满。 */
    private static final long WARN_INTERVAL_MILLIS = 10_000L;

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final KbCacheProperties properties;

    private final AtomicLong lastWarnAt = new AtomicLong(0L);

    public RedisKnowledgeBaseCache(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            KbCacheProperties properties) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;

        // 启动期校验而不是运行期判断：TTL 配成 0 或负数时，Redis 的 SETEX 会直接报错，
        // 而那个错误发生在第一个请求上（表现为"缓存不可用"），
        // 与真正的原因（配置写错了）隔着一次部署。启动失败堆栈最短。
        requirePositive(properties.getTtl(), "knowledgehub.cache.kb.ttl");
        requirePositive(properties.getNullTtl(), "knowledgehub.cache.kb.null-ttl");
    }

    @Override
    public CacheLookup<KbCacheEntry> get(long kbId) {
        if (!properties.isEnabled()) {
            return CacheLookup.miss();
        }
        try {
            String raw = redisTemplate.opsForValue().get(RedisKeys.kbInfo(kbId));
            if (raw == null) {
                return CacheLookup.miss();
            }
            if (NULL_SENTINEL.equals(raw)) {
                return CacheLookup.foundMissing();
            }
            return CacheLookup.found(objectMapper.readValue(raw, KbCacheEntry.class));
        } catch (DataAccessException | JsonProcessingException e) {
            // 连不上 Redis 与"缓存里是坏 JSON"走同一个分支：都当作没命中。
            // 坏 JSON 的情况会在下一次 put 时被覆盖（同一 key），不需要额外清理。
            warnThrottled("get", kbId, e);
            return CacheLookup.miss();
        }
    }

    @Override
    public void put(KbCacheEntry entry) {
        if (!properties.isEnabled() || entry == null) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(entry);
            redisTemplate.opsForValue().set(RedisKeys.kbInfo(entry.id()), json, properties.getTtl());
        } catch (DataAccessException | JsonProcessingException e) {
            warnThrottled("put", entry.id(), e);
        }
    }

    @Override
    public void putMissing(long kbId) {
        if (!properties.isEnabled()) {
            return;
        }
        try {
            redisTemplate.opsForValue()
                    .set(RedisKeys.kbInfo(kbId), NULL_SENTINEL, properties.getNullTtl());
        } catch (DataAccessException e) {
            warnThrottled("putMissing", kbId, e);
        }
    }

    @Override
    public void evict(long kbId) {
        // 删除不受 enabled 开关限制：关掉缓存之后，Redis 里可能还留着关闭之前写进去的值，
        // 下次打开开关就会立刻读到旧数据。删除操作本身很便宜，无条件执行更安全。
        try {
            redisTemplate.delete(RedisKeys.kbInfo(kbId));
        } catch (DataAccessException e) {
            // 删不掉就只能靠 TTL 自愈，这一点必须让运维看见——
            // 它是"数据可能要旧 5 分钟"的唯一线索。
            warnThrottled("evict", kbId, e);
        }
    }

    private void warnThrottled(String action, long kbId, Exception e) {
        long now = System.currentTimeMillis();
        long last = lastWarnAt.get();
        if (now - last >= WARN_INTERVAL_MILLIS && lastWarnAt.compareAndSet(last, now)) {
            log.warn("kb cache {} failed, degrade to database: kbId={}, reason={}",
                    action, kbId, e.toString());
        } else {
            log.debug("kb cache {} failed: kbId={}, reason={}", action, kbId, e.toString());
        }
    }

    private static void requirePositive(Duration value, String key) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalStateException(key + " must be a positive duration, got: " + value);
        }
    }
}
