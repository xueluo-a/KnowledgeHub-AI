package com.knowledgehub.common.redis;

/**
 * Redis key 的唯一定义处。
 *
 * 为什么要专门一个类，而不是在用的地方各自拼字符串：
 *   1) 排查时最痛苦的事情是"知道 Redis 里有脏数据、不知道哪些 key 是脏的"。
 *      所有 key 都带同一个前缀（kh:），SCAN 一次就能按用途分组，
 *      而不是在一堆别人的 key 里捞。
 *   2) 失效逻辑必须和写入逻辑用同一个 key。删缓存的地方拼错一个字符，
 *      表现是"偶尔读到旧值"，而且只在特定路径下复现——这类 bug 极难定位。
 *      集中定义后，编译期就只有一个拼写。
 *   3) 将来扩到多环境共用一个 Redis 实例时，改一处前缀就能让环境之间不串。
 *
 * 分层用冒号，与 Redis 社区的惯例一致：kh:kb:info:42 读起来就是
 * "KnowledgeHub / 知识库 / 基础信息 / id=42"。Redis Cluster 按 key 的
 * 哈希槽分片，前缀相同的 key 更容易落在同一槽上——本项目不用 Cluster，
 * 但保持这个习惯没有代价。
 *
 * 注意：本类里所有方法都只接受已经校验过的参数。
 *   idempotency 与 rateLimit 的 identity 来自用户输入（Idempotency-Key 头、
 *   用户 id、IP），拼接前必须先在调用方做长度与字符集校验，
 *   否则用户可以在 header 里塞冒号或超长串，伪造出别的用户的 key。
 */
public final class RedisKeys {

    /** 所有 key 的统一前缀。改它等于让线上全部缓存与限流状态一次性失效。 */
    private static final String ROOT = "kh:";

    private RedisKeys() {
    }

    /**
     * 知识库基础信息缓存：kh:kb:info:{kbId}
     *
     * 只放"内容"（名字、简介、owner、时间戳），不放权限。
     * 权限是按 (kbId, userId) 二维的，把它塞进这个 key 会让缓存变成二维表，
     * 且成员变更后的失效范围无法用一个 kbId 表达。
     */
    public static String kbInfo(long kbId) {
        return ROOT + "kb:info:" + kbId;
    }

    /**
     * 幂等记录：kh:idem:{scope}:{identity}
     *
     * scope 用来区分"客户端显式给的幂等键"和"服务端自动生成的窗口键"，
     * 两者 TTL 相差三个数量级（24 小时 vs 5 秒），混在一个命名空间里
     * 排查时看不出某条记录属于哪种语义。
     */
    public static String idempotency(String scope, String identity) {
        return ROOT + "idem:" + scope + ":" + identity;
    }

    /**
     * 令牌桶：kh:rl:{rule}:{identity}
     *
     * rule 进 key 而不是只做前缀：同一个人对问答与对查询用的是两个独立的桶。
     * 如果共用一个桶，连着问三个问题就会把查询接口的额度耗掉，
     * 用户看到的是"我只是问了几个问题，怎么列表都刷不出来了"。
     */
    public static String rateLimit(String rule, String identity) {
        return ROOT + "rl:" + rule + ":" + identity;
    }
}
