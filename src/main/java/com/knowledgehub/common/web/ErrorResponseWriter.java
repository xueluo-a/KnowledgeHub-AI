package com.knowledgehub.common.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.exception.ErrorCode;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 在过滤器（Filter）里输出统一错误响应。
 *
 * 为什么需要它：控制器抛异常时有 GlobalExceptionHandler 兜着，
 * 但 Filter 跑在 DispatcherServlet 之前，抛出的异常不会走 @RestControllerAdvice，
 * 只能自己把响应写出去。没有这一层，限流被拒时客户端会收到容器的默认错误页
 * （HTML 或空的 429），与其它接口的 JSON 协议不一致，前端要为它写第二套解析逻辑。
 *
 * 与 auth.security.SecurityJsonWriter 的关系（诚实记录重复）：
 *   两者做的是同一件事。没有在本周合并，是因为 SecurityJsonWriter 是包内可见
 *   （package-private）且只被安全层的 EntryPoint / AccessDeniedHandler 使用，
 *   把它提到 common 需要动 auth 模块并重新验证 401/403 的响应体，
 *   与本步"加限流"没有关系，混在一起改会让本来清晰的 diff 变脏。
 *   合并列入 V2 清理清单，届时保留本类、删掉 SecurityJsonWriter。
 *
 * 为什么不做成工具类的静态方法：
 *   需要 ObjectMapper（要复用 Spring 容器里那份，保证时间格式、命名策略
 *   与正常响应一致）。静态方法就得自己 new 一个，那两份 ObjectMapper
 *   的配置迟早会漂移——最典型的后果是某天加了全局的 null 字段忽略，
 *   结果只有过滤器写出的错误响应里还带着 null。
 */
@Component
public class ErrorResponseWriter {

    private static final Logger log = LoggerFactory.getLogger(ErrorResponseWriter.class);

    private final ObjectMapper objectMapper;

    public ErrorResponseWriter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void write(HttpServletResponse response, ErrorCode errorCode) throws IOException {
        write(response, errorCode, null);
    }

    /**
     * @param retryAfterSeconds 非空时写入 Retry-After 头（秒），用于 429/503。
     *                          按 HTTP 规范它是"建议客户端等待多久"，浏览器与压测工具
     *                          都认这个头；写进 body 里只有我们自己看得懂。
     */
    public void write(HttpServletResponse response, ErrorCode errorCode, Long retryAfterSeconds)
            throws IOException {

        // 响应已经提交说明后面已经有 Filter 或容器写过头了，此时再改状态码只会抛
        // IllegalStateException，把真正的原因（超限）掩盖成一个看不懂的 500。
        if (response.isCommitted()) {
            log.warn("response already committed, skip writing error body: code={}",
                    errorCode.getCode());
            return;
        }

        response.setStatus(errorCode.getHttpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        if (retryAfterSeconds != null) {
            response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
        }

        ApiResponse<Void> body = ApiResponse.error(
                errorCode.getCode(),
                errorCode.getMessage(),
                RequestContext.getRequestId());

        response.getWriter().write(objectMapper.writeValueAsString(body));
        response.getWriter().flush();
    }
}
