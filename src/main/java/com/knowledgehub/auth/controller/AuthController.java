package com.knowledgehub.auth.controller;

import com.knowledgehub.auth.dto.AuthResponse;
import com.knowledgehub.auth.dto.LoginRequest;
import com.knowledgehub.auth.dto.RefreshTokenRequest;
import com.knowledgehub.auth.dto.RegisterRequest;
import com.knowledgehub.auth.dto.UserView;
import com.knowledgehub.auth.security.UserPrincipal;
import com.knowledgehub.auth.service.AuthService;
import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口。
 *
 * Controller 只做三件事：接参数、调 Service、包响应体。
 * 没有一行 try-catch——异常统一由 GlobalExceptionHandler 收敛，
 * 也没有一行权限判断——认证由 SecurityConfig 的过滤器链负责。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /**
     * 注册成功返回 201 Created，而不是 200：
     * 语义上"服务器创建了一个新资源"，前端和网关都能据此做不同处理。
     */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<UserView> register(@Valid @RequestBody RegisterRequest request) {
        return ApiResponse.success(authService.register(request));
    }

    @PostMapping("/login")
    public ApiResponse<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return ApiResponse.success(authService.login(request));
    }

    @PostMapping("/refresh")
    public ApiResponse<AuthResponse> refresh(
            @Valid @RequestBody RefreshTokenRequest request) {
        return ApiResponse.success(authService.refresh(request.refreshToken()));
    }

    /**
     * 登出不要求认证（见 SecurityConfig 的说明）：访问令牌过期的用户也必须能撤销刷新令牌。
     * body 可选，传空也返回成功——登出是幂等操作。
     */
    @PostMapping("/logout")
    public ApiResponse<Void> logout(
            @RequestBody(required = false) RefreshTokenRequest request) {
        authService.logout(request == null ? null : request.refreshToken());
        return ApiResponse.success();
    }

    /**
     * @AuthenticationPrincipal 直接把 SecurityContext 里的 UserPrincipal 注进来，
     * 不需要每个方法都去 SecurityContextHolder.getContext() 里翻。
     */
    @GetMapping("/me")
    public ApiResponse<UserView> me(@AuthenticationPrincipal UserPrincipal principal) {
        if (principal == null) {
            // 理论上进不来：SecurityConfig 已要求认证。留这层是防御性编程——
            // 将来有人改了路径规则，这里能给出一条明确的错误而不是 NPE。
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "no principal in context");
        }
        return ApiResponse.success(authService.me(principal.id()));
    }
}
