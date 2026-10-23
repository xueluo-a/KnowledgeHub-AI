package com.knowledgehub.knowledge.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * knowledge_bases 表映射。
 *
 * deleted 为什么是 Long 而不是 Boolean/TINYINT：
 *   软删除标记要参与唯一索引 (owner_id, name, deleted)。若沿用 0/1，
 *   两条已删除的同名记录都是 1，唯一索引照样冲突，等于没解决 V1 的缺陷。
 *   改成"删除时写入该行 id"后，已删除行的取值天然互不相同，冲突才被真正解开。
 *   代价：不能再把 deleted 当布尔值用，判断"已删除"要写 deleted != 0。
 *
 * @TableLogic 的 value/delval 为什么写死而不吃全局配置：
 *   全局配置是 logic-delete-value: 1，那是 TINYINT 时代的写法；
 *   本表的删除语义是"写入行 id"，属于表级差异，必须在实体上覆盖。
 *   delval = "id" 会被 MyBatis-Plus 原样拼进 SET 子句：
 *   DELETE 接口最终执行的是 UPDATE knowledge_bases SET deleted = id WHERE id = ? AND deleted = 0。
 *   恰好因为它是"条件更新"，deleteById 返回的影响行数就等价于一次 CAS，
 *   能直接判断"这行是不是已被并发删掉"。
 */
@Getter
@Setter
@TableName("knowledge_bases")
public class KnowledgeBase {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 创建者用户ID；同时也是 kb_members 里 member_role=OWNER 的那个人 */
    private Long ownerId;

    private String name;

    private String description;

    @TableLogic(value = "0", delval = "id")
    private Long deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
