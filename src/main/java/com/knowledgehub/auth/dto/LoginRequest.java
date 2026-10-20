package com.knowledgehub.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 登录请求体。
 *
 * 这里故意不给 username 加格式校验（不像注册那样限制字符集）：
 * 登录失败一律返回同一条"凭证不正确"，如果入了参校验，攻击者就能靠
 * "400 参数格式错" vs "401 凭证错" 的差异推断出哪些用户名是合法格式，缩小爆破空间。
 */
public record LoginRequest(

        @NotBlank(message = "用户名不能为空")
        String username,

        @NotBlank(message = "密码不能为空")
        String password) {
}
