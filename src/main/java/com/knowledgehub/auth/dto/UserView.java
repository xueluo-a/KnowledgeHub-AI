package com.knowledgehub.auth.dto;

import com.knowledgehub.auth.entity.User;

import java.time.LocalDateTime;

/**
 * 对外的用户视图。
 *
 * 为什么不直接返回 User 实体：
 *   实体会把 passwordHash 一起序列化出去——这是最典型的敏感字段泄露，
 *   而且随着表结构演进，加一列就等于自动多暴露一个字段。
 *   用专门的 VO 意味着"暴露什么"是显式声明的，加字段必须有人主动改这里。
 */
public record UserView(
        Long id,
        String username,
        String email,
        String displayName,
        String role,
        LocalDateTime createdAt) {

    public static UserView from(User user) {
        return new UserView(
                user.getId(),
                user.getUsername(),
                user.getEmail(),
                user.getDisplayName(),
                user.getRole(),
                user.getCreatedAt());
    }
}
