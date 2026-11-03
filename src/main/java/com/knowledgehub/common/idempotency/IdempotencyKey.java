package com.knowledgehub.common.idempotency;

import java.time.Duration;

/**
 * 一次幂等判定的 key 与存活时间。
 *
 * @param value  完整的 Redis key（已含前缀）
 * @param ttl    该记录的存活时间，同时用于 409 响应的 Retry-After
 * @param source 这个 key 是客户端给的还是服务端自动生成的。
 *               只用于日志与排查：两者出问题时的处置方式完全不同
 *               （前者是前端复用 key，后者是去重窗口太短/太长）。
 * @param payloadDigest 请求体摘要，未读 body 时为空串。
 *               记录它是为了在"同一个 key 配不同 body"时能在日志里看出这是误用，
 *               而不是把它当成正常的重放。
 */
public record IdempotencyKey(String value, Duration ttl, String source, String payloadDigest) {

    /** 客户端显式提供 Idempotency-Key 头。 */
    public static final String SOURCE_HEADER = "header";

    /** 服务端按 (userId + method + path + body) 自动生成。 */
    public static final String SOURCE_AUTO = "auto";
}
