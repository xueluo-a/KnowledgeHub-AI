package com.knowledgehub.knowledge.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 修改成员角色的请求体。
 *
 * 只有一个字段：要改成什么角色。
 * 改谁由路径参数决定，谁能改由令牌决定——请求体里不放任何身份信息。
 *
 * role 的 @Pattern 白名单理由同 KbMemberAddRequest：
 * 让非法取值在入口变成 400，而不是在 KbRole.fromValue 里变成 500。
 */
public record KbMemberUpdateRequest(

        @NotNull(message = "角色不能为空")
        @Pattern(regexp = "VIEWER|EDITOR|OWNER", message = "角色只能是 VIEWER / EDITOR / OWNER")
        String role) {
}
