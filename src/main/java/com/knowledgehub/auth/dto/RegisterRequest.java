package com.knowledgehub.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 注册请求体。
 *
 * 用 record：请求体是"一次性的值"，没有行为、不该被修改，record 天然符合。
 * 校验注解写在组件上，配合 Controller 的 @Valid，失败时由 GlobalExceptionHandler
 * 的 MethodArgumentNotValidException 分支转成 FieldViolation 列表——前端能直接
 * 定位到哪个输入框要标红。
 *
 * 密码规则只约束长度不约束复杂度：复杂度规则（必须含大小写+符号）在 NIST 800-63B
 * 里已被认为收益低于长度，且会让用户写便利贴。长度 + 限流才是真正有效的组合。
 */
public record RegisterRequest(

        @NotBlank(message = "用户名不能为空")
        @Pattern(
                regexp = "^[A-Za-z0-9_]{3,32}$",
                message = "用户名只能包含字母、数字、下划线，长度 3-32")
        String username,

        @NotBlank(message = "邮箱不能为空")
        @Email(message = "邮箱格式不正确")
        @Size(max = 255, message = "邮箱长度不能超过 255")
        String email,

        @NotBlank(message = "密码不能为空")
        @Size(min = 8, max = 64, message = "密码长度必须在 8-64 之间")
        String password,

        @NotBlank(message = "昵称不能为空")
        @Size(max = 64, message = "昵称长度不能超过 64")
        String displayName) {
}
