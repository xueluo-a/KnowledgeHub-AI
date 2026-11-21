package com.knowledgehub.knowledge.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 添加成员请求体。
 *
 * role 为什么在入口用 @Pattern 白名单，而不是交给 KbRole.fromValue 判断：
 *   fromValue 对未知值的语义是"库里被写坏了，属于系统内部错误"，抛 INTERNAL_ERROR(500)。
 *   如果让用户的输入走到那一层，一次手误（比如传 "owner" 小写）就会变成 500，
 *   日志里出现一条"内部错误"，而真正的原因只是一个大小写。
 *   在入口用正则拦住，返回 400 并说明允许的取值，错误才对得起调用方。
 *
 * 为什么不接受 ownerId 之类的字段：
 *   给谁加成员由 userId 决定，但"谁有权加"永远来自令牌，
 *   请求体里出现任何身份字段都是越权入口。
 */
public record KbMemberAddRequest(

        @NotNull(message = "用户ID不能为空")
        Long userId,

        @NotNull(message = "角色不能为空")
        @Pattern(regexp = "VIEWER|EDITOR|OWNER", message = "角色只能是 VIEWER / EDITOR / OWNER")
        String role) {
}
