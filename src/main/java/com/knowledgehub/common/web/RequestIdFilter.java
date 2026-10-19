package com.knowledgehub.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
/**
 * 请求追踪过滤器：每个请求生成 requestId，写入 MDC（日志）与响应头（客户端），
 * 请求结束必须清理，否则 Tomcat 线程池会把上一个请求的 ID 泄漏给下一个请求。
 *
 * 为什么用 OncePerRequestFilter 而不是实现 Filter：
 * 原生 Filter 在请求转发（forward）/包含（include）时会再次执行，
 * requestId 被覆盖、MDC 被重复清理；OncePerRequestFilter 保证一次请求只跑一次。
 *
 * 为什么不继承客户端传入的 X-Request-Id：客户端输入不可信，可伪造、可携带
 * 特殊字符污染日志。统一由服务端生成；将来若接入网关链路追踪，再增加
 * 「合法字符白名单校验后继承」的逻辑，见文档选型说明。
 *
 * 为什么加 @Order(HIGHEST_PRECEDENCE)：第 2 周接入 Spring Security 后，
 * 安全过滤器链默认排在普通 @Component Filter 前面，让链路尽早拿到 requestId，
 * 安全相关的日志才能带上它。
 */

@Order(Ordered.HIGHEST_PRECEDENCE)
@Component
public class RequestIdFilter extends OncePerRequestFilter {

    private static final Logger log =
            LoggerFactory.getLogger(RequestIdFilter.class);

    public static final String HEADER_NAME = "X-Request-Id";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain)
            throws ServletException, IOException {

        String requestId = UUID.randomUUID().toString();

        try {
            RequestContext.setRequestId(requestId);
            response.setHeader(HEADER_NAME, requestId);
            filterChain.doFilter(request, response);
        } finally {
            log.debug("HTTP request completed: method={}, uri={}",
                    request.getMethod(), request.getRequestURI());
            RequestContext.clear();
        }
    }
}