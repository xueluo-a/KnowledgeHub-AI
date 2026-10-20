package com.knowledgehub.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.knowledgehub.common.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 已认证但权限不足时的出口：返回 403 + 统一响应体。
 *
 * 与 GlobalExceptionHandler 里的 AccessDeniedException 分支分工如下：
 *   - 过滤器链层面拦下的拒绝（anyRequest().authenticated()、路径级角色规则）→ 走这里；
 *   - 进入 Controller 后由 @PreAuthorize 抛出的拒绝 → 走 GlobalExceptionHandler。
 * 两条路径都产出同一种响应体，前端无需感知差异。
 */
@Component
public class RestAccessDeniedHandler implements AccessDeniedHandler {

    private final ObjectMapper objectMapper;

    public RestAccessDeniedHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void handle(
            HttpServletRequest request,
            HttpServletResponse response,
            AccessDeniedException accessDeniedException) throws IOException {

        SecurityJsonWriter.write(response, ErrorCode.FORBIDDEN, objectMapper);
    }
}
