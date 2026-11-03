package com.knowledgehub.common.ratelimit;

import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.common.security.AuthenticatedUser;
import com.knowledgehub.common.web.ErrorResponseWriter;
import com.knowledgehub.common.web.WebFilterOrder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 限流过滤器：把准入控制放在业务代码之前。
 *
 * 为什么是 Filter 而不是 HandlerInterceptor 或 AOP：
 *   1) 越早拒绝越省资源。Interceptor 跑在 DispatcherServlet 内部，
 *      那时参数绑定、multipart 解析都已经做完了——对一个要被拒绝的 20MB 上传，
 *      我们已经白读了 20MB。Filter 在解析之前就能返回 429。
 *   2) 限流是协议层的事（HTTP 429 + Retry-After 头），与"哪个 Controller 方法"无关。
 *      AOP 只能拦到方法调用，拦不到 404（路径根本没匹配上）这类请求。
 *   代价：拿不到 @RequestBody，也拿不到方法上的注解，所以规则只能按
 *   "方法 + 路径"配置，不能按业务方法名配置。对限流这个场景够了。
 *
 * 为什么在 Security 之后（order -90 > -100）：
 *   按用户限流需要 userId，而 userId 是 JwtAuthenticationFilter 写进
 *   SecurityContext 的。放在安全链之前只能拿到 IP，那就退化成按 IP 限流——
 *   同一个办公室的人会互相挤占额度。
 *   代价：未通过认证的请求（401）根本到不了这里，所以"拿无效 token 刷接口"
 *   不受本限流保护。那类流量应该由网关/Nginx 的 IP 限流挡，
 *   属于部署层职责，不在本周范围。登录接口是 permitAll，能走到这里，
 *   所以密码爆破仍然受保护。
 *
 * 为什么跳过 /actuator/**：
 *   健康检查是容器编排的探针（docker healthcheck、K8s liveness），
 *   间隔通常是 1~10 秒。如果它被限流拒绝，编排系统会认为容器不健康，
 *   把本来正常的实例重启掉——一次配置失误会变成"容器反复重启"。
 *   探针是内网可信流量，不过限流器。
 */
@Component
@Order(WebFilterOrder.RATE_LIMIT)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private static final String ACTUATOR_PREFIX = "/actuator/";

    private final RateLimitProperties properties;
    private final RateLimitRuleMatcher ruleMatcher;
    private final TokenBucketRateLimiter rateLimiter;
    private final ErrorResponseWriter errorResponseWriter;

    public RateLimitFilter(
            RateLimitProperties properties,
            RateLimitRuleMatcher ruleMatcher,
            TokenBucketRateLimiter rateLimiter,
            ErrorResponseWriter errorResponseWriter) {
        this.properties = properties;
        this.ruleMatcher = ruleMatcher;
        this.rateLimiter = rateLimiter;
        this.errorResponseWriter = errorResponseWriter;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        if (!properties.isEnabled() || isProbe(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        RateLimitRule rule = ruleMatcher.resolve(request);
        String identity = identityOf(rule, request);

        RateLimitDecision decision = rateLimiter.tryAcquire(rule, identity);

        // 三个头在放行时也写：客户端可以据此自适应（剩余很少时降速），
        // 排查问题时也能直接看到"刚才那次请求用掉的是哪个额度"。
        // remaining 为 -1 表示限流器降级（Redis 不可用），此时不写这个头，
        // 让客户端看到的是"没有这个信息"，而不是"剩 -1 个"。
        response.setHeader("X-RateLimit-Rule", rule.getName());
        response.setHeader("X-RateLimit-Limit", String.valueOf(rule.getCapacity()));
        if (decision.remaining() >= 0) {
            response.setHeader("X-RateLimit-Remaining", String.valueOf(decision.remaining()));
        }

        if (!decision.allowed()) {
            long retryAfterSeconds = toRetryAfterSeconds(decision.retryAfterMillis());
            log.info("rate limit exceeded: rule={}, identity={}, uri={}, retryAfterSeconds={}",
                    rule.getName(), identity, request.getRequestURI(), retryAfterSeconds);
            errorResponseWriter.write(response, ErrorCode.RATE_LIMIT_EXCEEDED, retryAfterSeconds);
            return;
        }

        if (decision.degraded()) {
            // 降级时每个请求都会走到这里，用 debug 级别避免把日志刷满；
            // 真正的"Redis 挂了"由 TokenBucketRateLimiter 的 warn（同一时刻只打一条）
            // 与 /actuator/health 的 redis 项负责报警。
            log.debug("rate limit degraded, request allowed: rule={}, identity={}",
                    rule.getName(), identity);
        }

        filterChain.doFilter(request, response);
    }

    private boolean isProbe(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith(ACTUATOR_PREFIX);
    }

    private String identityOf(RateLimitRule rule, HttpServletRequest request) {
        if (rule.getScope() == RateLimitScope.USER) {
            Long userId = currentUserId();
            if (userId != null) {
                return "u:" + userId;
            }
            // 规则要求按用户限流，但拿不到身份（理论上不该发生：受保护路径都需要认证）。
            // 退化成按 IP 而不是"不限流"：宁可误伤同 IP 的其他人，
            // 也不要在一个本该限流的接口上出现完全无限制的分支。
            return "ip:" + clientIp(request);
        }
        return "ip:" + clientIp(request);
    }

    /**
     * 客户端 IP。
     *
     * 为什么只用 getRemoteAddr()、不读 X-Forwarded-For：
     *   该头由客户端随意伪造，直接信任它等于把限流键交给攻击者——
     *   每次请求换一个伪造 IP 就能绕过全部限流。
     *   部署在 Nginx 后面时，正确做法是开启 Boot 的
     *   server.forward-headers-strategy=framework，让容器把可信代理传来的
     *   真实地址写进 remoteAddr；那时本方法不需要改一行代码。
     *   这是"信任边界要显式"的一次具体体现：谁可以设置这个值，决定了能不能用它。
     */
    private String clientIp(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        return remote == null ? "unknown" : remote;
    }

    private Long currentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return null;
        }
        Object principal = authentication.getPrincipal();
        if (principal instanceof AuthenticatedUser user) {
            return user.id();
        }
        return null;
    }

    /**
     * Retry-After 用秒并向上取整：不足 1 秒时给 1。
     * 给 0 会被部分客户端理解为"立刻重试"，从而在限流窗口内反复撞墙。
     */
    private static long toRetryAfterSeconds(long retryAfterMillis) {
        if (retryAfterMillis <= 0) {
            return 1L;
        }
        return Math.max(1L, (retryAfterMillis + 999L) / 1000L);
    }
}
