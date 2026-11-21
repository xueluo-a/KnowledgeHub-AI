package com.knowledgehub.knowledge.dto;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 成员列表查询的"行对象"，只服务于 MyBatis 的结果映射。
 *
 * 为什么用可变类 + setter 而不是 record：
 *   与 KbListRow 同一个理由——MyBatis 填 record 走构造器映射、参数按位置匹配，
 *   多一列少一列或调换两个同类型字段的顺序都会静默填错；setter 映射按名字匹配，
 *   列名对不上立刻暴露成 null。
 *
 * 为什么字段名是 role 而不是 memberRole：
 *   前端拿到的是"这个人在这库里的角色"，语境已经足够明确。
 *   SQL 里用 m.member_role AS role 对齐，避免把表结构命名泄漏到接口层。
 */
@Getter
@Setter
public class KbMemberRow {

    /** 成员的用户 id，也是接口里定位成员的标识（不暴露 kb_members.id）。 */
    private Long userId;

    private String username;

    private String displayName;

    /** VIEWER / EDITOR / OWNER */
    private String role;

    /** 加入时间，来自 kb_members.created_at */
    private LocalDateTime joinedAt;
}
