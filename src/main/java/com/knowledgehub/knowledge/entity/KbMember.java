package com.knowledgehub.knowledge.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * kb_members 表映射：第二层 ACL（用户 ↔ 知识库）。
 *
 * 知识库的拥有者也会有一行 member_role=OWNER 的记录，
 * 这样"谁能访问这个库"永远只用查一张表，业务代码不需要 union owner_id。
 */
@Getter
@Setter
@TableName("kb_members")
public class KbMember {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long kbId;

    private Long userId;

    /** OWNER / EDITOR / VIEWER，与 KbRole 枚举一一对应 */
    private String memberRole;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
