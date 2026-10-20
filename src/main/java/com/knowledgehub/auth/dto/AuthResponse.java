package com.knowledgehub.auth.dto;

/**
 * 登录 / 刷新成功的返回体。
 *
 * 为什么把 expiresIn 也返回：前端要在访问令牌过期前主动续期。
 * 如果只返回令牌不给有效期，前端只能"收到一次 401 再去刷新"，
 * 那样每个用户每 15 分钟必然会经历一次失败请求（包括正在提交的表单）。
 *
 * @param accessToken  短期访问令牌，放 Authorization: Bearer 头
 * @param refreshToken 长期刷新令牌，只在 /auth/refresh 与 /auth/logout 使用
 * @param tokenType    固定 Bearer，符合 RFC 6750
 * @param expiresIn    accessToken 有效期（秒）
 * @param user         当前登录用户信息，避免前端登录后再单独调一次 /auth/me
 */
public record AuthResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn,
        UserView user) {
}
