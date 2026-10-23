package com.knowledgehub.knowledge.dto;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 知识库列表查询的"行对象"，只服务于 MyBatis 的结果映射。
 *
 * 为什么不直接把 IPage&lt;KbView&gt; 交给 Mapper（KbView 是个 record）：
 *   MyBatis 填 record 需要走构造器映射，参数按**位置**匹配列。少一列、多一列、
 *   调换两个同类型字段的顺序，都会静默填错或填 null，编译期毫无提示。
 *   setter 映射按**名字**匹配，列名和属性名对不上会立刻暴露成 null，好排查。
 *
 * 为什么不让它直接当 API 返回体：
 *   它是可变对象且带着查询专用的 my_role 拼装逻辑，属于持久层产物。
 *   对外用不可变的 KbView（record），字段增减必须有人显式改 KbView.from()。
 */
@Getter
@Setter
public class KbListRow {

    private Long id;

    private Long ownerId;

    private String name;

    private String description;

    /** 当前用户在库内的角色，来自 kb_members.member_role */
    private String myRole;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
