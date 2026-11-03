package com.knowledgehub.common.ratelimit;

/**
 * 一次限流判定的结果。
 *
 * @param allowed           是否放行
 * @param remaining         剩余令牌（向下取整）；Redis 不可用时为 -1，表示"未知"
 * @param retryAfterMillis  被拒时建议等待的毫秒数；放行或未知时为 0
 * @param degraded          true 表示 Redis 不可用、本次判定是"放行且无法计数"。
 *                          单独标出来是为了让日志与压测报告能区分
 *                          "真的没超限" 与 "限流器根本没工作"——
 *                          后者如果在报告里被误读成"系统很健康"，结论会完全反过来。
 */
public record RateLimitDecision(
        boolean allowed,
        long remaining,
        long retryAfterMillis,
        boolean degraded) {

    public static RateLimitDecision allow(long remaining) {
        return new RateLimitDecision(true, remaining, 0L, false);
    }

    public static RateLimitDecision deny(long retryAfterMillis) {
        return new RateLimitDecision(false, 0L, Math.max(0L, retryAfterMillis), false);
    }

    /** Redis 故障时的降级结果：放行，且明确标记这次没有真正计数。 */
    public static RateLimitDecision degradedAllow() {
        return new RateLimitDecision(true, -1L, 0L, true);
    }
}
