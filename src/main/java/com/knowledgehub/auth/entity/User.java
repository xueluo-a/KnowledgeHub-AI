package com.knowledgehub.auth.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * users 表映射。
 *
 * 字段全部用包装类型（Integer 而不是 int）：MP 的 insert 默认跳过 null 字段，
 * 这样"没设置的列"交给数据库默认值，而不是被 0 覆盖。用基本类型就永远不会有 null，
 * 一旦漏赋值就会把 0 写进去，比如把 status 写成 0（禁用）直接锁死账号。
 *
 * 不继承任何 BaseEntity：users 是唯一没有 deleted 列的表，
 * 硬套一个带 deleted 的基类会让 MP 生成 `WHERE deleted = 0` 而报列不存在。
 */
@Getter
@Setter
@TableName("users")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    private String email;

    /** BCrypt 哈希，禁止出现明文 */
    private String passwordHash;

    private String displayName;

    /** 1-正常 0-禁用 */
    private Integer status;

    /** 第一层 ACL：USER / ADMIN */
    private String role;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
