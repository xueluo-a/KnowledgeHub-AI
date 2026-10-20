package com.knowledgehub.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 刷新 / 登出请求体：只需带上 refresh token。
 * 放在 body 而不是 URL 参数里，是为了不让令牌落进访问日志、浏览器历史和 Referer 头。
 */
public record RefreshTokenRequest(

        @NotBlank(message = "刷新令牌不能为空")
        String refreshToken) {
}
