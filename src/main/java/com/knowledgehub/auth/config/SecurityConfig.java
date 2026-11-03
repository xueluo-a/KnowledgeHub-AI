package com.knowledgehub.auth.config;

import com.knowledgehub.auth.security.JwtAuthenticationFilter;
import com.knowledgehub.auth.security.JwtProperties;
import com.knowledgehub.auth.security.RestAccessDeniedHandler;
import com.knowledgehub.auth.security.RestAuthenticationEntryPoint;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * 安全配置：一条无状态的 JWT 过滤器链。
 *
 * 四个关键决策（每条都有代价，写在下面）：
 *
 * 1. CSRF 关闭。
 *    代价与理由：CSRF 攻击依赖浏览器自动携带 Cookie。本项目的凭据是前端放在
 *    Authorization 头里的令牌，浏览器不会自动附上，攻击者站点也读不到它。
 *    如果将来把令牌改成 Cookie 存储，这一行必须改回来，否则就是真实的 CSRF 漏洞。
 *
 * 2. 会话策略 STATELESS。
 *    不创建 HttpSession，每个请求都靠令牌自证身份。
 *    代价：失去"服务端主动踢人"的能力——所以才有 refresh token 表来支持撤销。
 *
 * 3. /auth/logout 设为 permitAll。
 *    理由：access token 只有 15 分钟，用户很可能在它过期后才点退出。
 *    如果要求认证，过期的用户既退不出去、又留着长期有效的 refresh token。
 *    撤销动作本身需要持有 refresh token 明文才能触发，开放它不构成越权。
 *
 * 4. JWT 过滤器插在 UsernamePasswordAuthenticationFilter 之前。
 *    理由：那是 Spring Security 过滤器链里处理"认证"的位置，我们的解析逻辑
 *    必须先于后面的授权判断执行，identity 才来得及放进 SecurityContext。
 *
 * 方法级权限（@PreAuthorize）由 @EnableMethodSecurity 打开；本周边界只到
 * "登录能拿到身份"，具体的知识库接口在第 3 周接线时使用它。
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(JwtProperties.class)
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAuthenticationFilter jwtAuthenticationFilter,
            RestAuthenticationEntryPoint authenticationEntryPoint,
            RestAccessDeniedHandler accessDeniedHandler) throws Exception {

        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // 浏览器跨域预检不带凭据，必须放行，否则前端所有请求都会莫名其妙 CORS 失败
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(
                                "/api/v1/auth/register",
                                "/api/v1/auth/login",
                                "/api/v1/auth/refresh",
                                "/api/v1/auth/logout").permitAll()
                        // 健康检查给运维探活用，不应要求令牌
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                        // 指标只给管理员（第 11 周收紧）。
                        // 原来它落在 anyRequest().authenticated() 里，等于任何登录用户
                        // 都能读到全站端点的调用次数与耗时分布——这既是内部结构泄露
                        // （能看到还没上线的接口名），也给了一条"低成本探测系统规模"的路径。
                        // 压测读取 P95 时用管理员令牌，正好复用已有的 role 体系。
                        .requestMatchers("/actuator/metrics", "/actuator/metrics/**")
                        .hasRole("ADMIN")
                        .requestMatchers(
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/swagger-ui.html").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .addFilterBefore(jwtAuthenticationFilter,
                        UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * BCrypt：自带随机盐，同一密码两次哈希结果不同，防彩虹表；
     * 计算成本可调（默认 10 轮，约 50-100ms），故意让暴力破解变慢。
     * 代价是登录接口天然有 ~100ms 的 CPU 开销，这是设计取舍，不是性能问题。
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
