package com.knowledgehub.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.knowledgehub.common.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 未认证时的出口：返回 401 + 统一响应体。
 *
 * 为什么需要它：Spring Security 默认返回一个空白 401 或重定向到登录页。
 * 前后端分离项目里前端只认 {code, message, requestId} 结构，
 * 所以必须自己接管，否则前端拿到一个空 body 无法区分"没登录"和"服务挂了"。
 *
 * 为什么区分 TOKEN_EXPIRED / TOKEN_INVALID：
 *   前端行为完全不同——过期就去调 /auth/refresh 静默续期，
 *   无效则直接清本地令牌跳登录页。都返回 UNAUTHORIZED 的话，前端只能一刀切。
 *   根因由 JwtAuthenticationFilter 写进 request 属性，这里读出来。
 */
@Component
public class RestAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ObjectMapper objectMapper;

    public RestAuthenticationEntryPoint(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException) throws IOException {

        Object attribute = request.getAttribute(
                JwtAuthenticationFilter.AUTH_ERROR_ATTRIBUTE);

        ErrorCode errorCode = attribute instanceof ErrorCode code
                ? code
                : ErrorCode.UNAUTHORIZED;

        SecurityJsonWriter.write(response, errorCode, objectMapper);
    }
}
