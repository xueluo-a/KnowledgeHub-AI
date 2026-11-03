package com.knowledgehub.knowledge.cache;

import com.knowledgehub.common.cache.CacheLookup;

/**
 * 知识库基础信息缓存的门面。
 *
 * 为什么抽接口而不是让 Service 直接依赖 Redis 实现：
 *   1) 缓存是可替换的基础设施。将来换成 Caffeine（单机）+ Redis（共享）两级，
 *      或者为了写测试换成内存实现，调用方不应该跟着改。
 *      这与第 7 周 EmbeddingProvider、第 4 周 ObjectStorage 同一个思路：
 *      跨"技术边界"的依赖一律先有接口。
 *   2) 让"哪里用了缓存"变成可 grep 的事实。Service 里出现的是
 *      kbCache.get(...)，而不是散落的 redisTemplate.opsForValue().get(...)——
 *      后者会让"缓存覆盖了哪些读路径"变成需要通读代码才能回答的问题。
 *
 * 本接口只有四个方法，刻意不做 getOrLoad（"没命中就调数据库回填"的模板方法）：
 *   回填逻辑需要同时决定"回源时查什么、空结果怎么处理、事务提交后怎么失效"，
 *   这三件事只有调用方（KnowledgeBaseServiceImpl）知道。
 *   把它塞进接口会让缓存层反向依赖业务层的查询方式，
 *   换缓存实现时还要连带理解业务逻辑——这就是典型的抽象泄漏。
 */
public interface KnowledgeBaseCache {

    /**
     * 读缓存。实现方在任何 Redis 异常下都必须返回 {@link CacheLookup#miss()}，
     * 不允许把异常抛给调用方——缓存故障不该让接口挂掉（理由见实现类注释）。
     */
    CacheLookup<KbCacheEntry> get(long kbId);

    /** 回填一条存在的记录。 */
    void put(KbCacheEntry entry);

    /**
     * 回填"这个 id 不存在"。
     *
     * 存在的意义是防穿透：拿不存在的 kbId 反复请求时，每次都查库就是给了
     * 攻击者一个稳定的放大器（一个 HTTP 请求换来一次主键查询）。
     */
    void putMissing(long kbId);

    /**
     * 删除缓存。更新与删除路径都要调它，且必须在事务提交之后调
     * （理由见 KnowledgeBaseServiceImpl 的 evictAfterCommit）。
     */
    void evict(long kbId);
}
