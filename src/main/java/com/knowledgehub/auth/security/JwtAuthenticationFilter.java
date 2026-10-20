package com.knowledgehub.auth.security;

import com.knowledgehub.common.exception.ErrorCode;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * 从 Authorization: Bearer &lt;token&gt; 里取出访问令牌，解析后把身份放进 SecurityContext。
 *
 * 三个重要设计：
 *
 * 1. 解析失败不在过滤器里抛异常。
 *    过滤器跑在 DispatcherServlet 之前，这里抛出的异常不会经过 @RestControllerAdvice，
 *    请求会直接变成容器默认的 500 错误页。正确做法是"当作匿名用户放行"，
 *    由后面的授权规则拦下，再由 RestAuthenticationEntryPoint 输出统一的 401 响应体。
 *    失败原因（过期 / 无效）先写进 request 属性，供 EntryPoint 决定错误码。
 *
 * 2. 没有令牌也照样放行。
 *    /auth/login、/auth/register 这类公开接口本来就该无令牌通过，
 *    拦不拦由 SecurityConfig 的 authorizeHttpRequests 决定，不在过滤器里做业务判断。
 *
 * 3. 权限字符串必须加 ROLE_ 前缀。
 *    hasRole("ADMIN") 底层查的是 ROLE_ADMIN，这是 Spring Security 的历史约定，
 *    写成 "ADMIN" 会让所有 hasRole 判定全部失效（而且不报错，只是永远 403）。
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    /** 认证失败的根因，由 EntryPoint 读取以决定返回 TOKEN_EXPIRED 还是 TOKEN_INVALID */
    public static final String AUTH_ERROR_ATTRIBUTE = "com.knowledgehub.auth.error";

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String ROLE_PREFIX = "ROLE_";

    private static final Logger log =
            LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private final JwtTokenProvider tokenProvider;

    public JwtAuthenticationFilter(JwtTokenProvider tokenProvider) {
        this.tokenProvider = tokenProvider;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain)
            throws ServletException, IOException {

        String header = request.getHeader(HttpHeaders.AUTHORIZATION);

        if (header != null && header.startsWith(BEARER_PREFIX)) {
            String token = header.substring(BEARER_PREFIX.length()).trim();
            try {
                UserPrincipal principal = tokenProvider.parseAccessToken(token);

                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(
                                principal,
                                null,
                                List.of(new SimpleGrantedAuthority(
                                        ROLE_PREFIX + principal.role())));
                authentication.setDetails(
                        new WebAuthenticationDetailsSource().buildDetails(request));

                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (ExpiredJwtException exception) {
                log.debug("Access token expired: uri={}", request.getRequestURI());
                request.setAttribute(AUTH_ERROR_ATTRIBUTE, ErrorCode.TOKEN_EXPIRED);
            } catch (JwtException | IllegalArgumentException exception) {
                log.debug("Access token invalid: uri={}, reason={}",
                        request.getRequestURI(), exception.getMessage());
                request.setAttribute(AUTH_ERROR_ATTRIBUTE, ErrorCode.TOKEN_INVALID);
            }
        }

        filterChain.doFilter(request, response);
    }
}
