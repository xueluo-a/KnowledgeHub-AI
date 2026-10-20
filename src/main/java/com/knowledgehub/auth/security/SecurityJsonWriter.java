package com.knowledgehub.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.common.web.RequestContext;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 安全层统一响应体输出。
 *
 * 为什么单独抽一个：EntryPoint（401）和 AccessDeniedHandler（403）要写的东西一模一样，
 * 只是错误码不同。抽出来后两处都只关心"用哪个 ErrorCode"，
 * 响应结构永远和业务接口保持一致（前端不需要为安全错误写第二套解析逻辑）。
 */
final class SecurityJsonWriter {

    private SecurityJsonWriter() {
    }

    static void write(
            HttpServletResponse response,
            ErrorCode errorCode,
            ObjectMapper objectMapper) throws IOException {

        response.setStatus(errorCode.getHttpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());

        ApiResponse<Void> body = ApiResponse.error(
                errorCode.getCode(),
                errorCode.getMessage(),
                RequestContext.getRequestId());

        // 直接写 output stream：这里已经离开 MVC 的返回值处理流程，
        // 没有消息转换器可用，只能自己序列化。
        response.getWriter().write(objectMapper.writeValueAsString(body));
        response.getWriter().flush();
    }
}
