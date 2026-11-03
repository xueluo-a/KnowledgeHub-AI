package com.knowledgehub.knowledge.cache;

import com.knowledgehub.common.cache.CacheLookup;
import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDateTime;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 缓存三态与失效的集成测试（真实 Redis 容器）。
 *
 * 为什么必须用真 Redis 而不是内存 Map：
 *   被测的行为里有一半是"Redis 特有的"——空值哨兵的字符串形态、
 *   序列化后的 JSON、TTL 的语义。用 Map 替身只能证明"我写了一个 Map"。
 *
 * 为什么这个类不加 @Transactional：
 *   本类验证的是缓存，而缓存不参与数据库事务。加了 @Transactional 之后
 *   测试回滚，但 Redis 里的写入不会回滚，反而更容易串味；
 *   更要紧的是"事务提交后删缓存"这条逻辑在回滚的事务里根本不会触发，
 *   会让人误以为它没实现。这里改为在 @BeforeEach 里清空所有 kh:* 前缀的 key。
 */
@SpringBootTest
class KnowledgeBaseCacheIntegrationTest extends IntegrationTestSupport {

    @Autowired
    private KnowledgeBaseCache cache;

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
    @DisplayName("未命中 → 回填 → 命中，且值完整往返")
    void missThenPutThenHit() {
        CacheLookup<KbCacheEntry> before = cache.get(7L);
        assertThat(before.hit()).as("空 Redis 上必须是未命中").isFalse();
        assertThat(before.value()).isNull();

        LocalDateTime created = LocalDateTime.of(2026, 11, 3, 10, 0, 0, 123_000_000);
        LocalDateTime updated = LocalDateTime.of(2026, 11, 3, 10, 30, 0, 456_000_000);
        cache.put(new KbCacheEntry(7L, 42L, "制度库", "公司制度", created, updated));

        CacheLookup<KbCacheEntry> after = cache.get(7L);
        assertThat(after.hit()).isTrue();
        assertThat(after.value()).isNotNull();
        assertThat(after.value().id()).isEqualTo(7L);
        assertThat(after.value().ownerId()).isEqualTo(42L);
        assertThat(after.value().name()).isEqualTo("制度库");
        assertThat(after.value().description()).isEqualTo("公司制度");
        // 毫秒精度必须保留：DATETIME(3) 存到毫秒，缓存往返丢了毫秒会让
        // "更新时间不变"这类判断在缓存命中时失效
        assertThat(after.value().createdAt()).isEqualTo(created);
        assertThat(after.value().updatedAt()).isEqualTo(updated);
    }

    @Test
    @DisplayName("空值标记：命中但值为 null，与未命中是两种结果")
    void negativeMarkerIsDistinctFromMiss() {
        cache.putMissing(99L);

        CacheLookup<KbCacheEntry> lookup = cache.get(99L);

        assertThat(lookup.hit()).as("空值标记必须算命中，否则防穿透完全失效").isTrue();
        assertThat(lookup.value()).isNull();
    }

    @Test
    @DisplayName("evict 之后重新变回未命中")
    void evictRemovesEntry() {
        cache.put(new KbCacheEntry(5L, 1L, "产品文档", null,
                LocalDateTime.now(), LocalDateTime.now()));
        assertThat(cache.get(5L).hit()).isTrue();

        cache.evict(5L);

        assertThat(cache.get(5L).hit()).isFalse();
    }

    @Test
    @DisplayName("key 形态可读：kh:kb:info:{id}，且值是可读 JSON（不是 JDK 序列化二进制）")
    void storedValueIsReadableJson() {
        cache.put(new KbCacheEntry(11L, 2L, "研发流程", "发布规范",
                LocalDateTime.of(2026, 11, 3, 9, 0), LocalDateTime.of(2026, 11, 3, 9, 0)));

        String raw = redisTemplate.opsForValue().get("kh:kb:info:11");

        assertThat(raw).isNotNull();
        // 这两条断言守的是"排查时可以 redis-cli 直接看懂"这个承诺
        assertThat(raw).contains("\"name\":\"研发流程\"");
        assertThat(raw).startsWith("{");
    }
}
