package com.knowledgehub.conversation.entity;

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
 * conversations 表映射。
 *
 * deleted 沿用"删除时写入行 id"的方案（与知识库、文档一致）：
 *   会话允许删后重建同名（用户删掉「报销流程」后又开一个同名会话），
 *   如果 deleted 是 0/1 且将来给 (user_id, title) 加唯一约束，就会出现
 *   "删了却建不了同名"的老问题。现在没有唯一约束，但方案保持一致，
 *   以后加约束时不用回头改数据。
 *
 * lastMessageAt 是冗余列，只用于列表排序，不参与任何业务判断。
 * 为什么承认它是冗余的还要留：见 V8 脚本里 conversations 表的长注释——
 * 让列表页能走索引排序，代价是写入消息时多一次 update。
 */
@Getter
@Setter
@TableName("conversations")
public class Conversation {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 会话拥有者。会话不共享，检索范围由该用户的 ACL 决定，与会话本身无关。 */
    private Long userId;

    /** 首轮提问时生成，之后不变。不做"AI 自动起标题"：那是额外一次模型调用，V2 范围外。 */
    private String title;

    /** 最后一条消息的时间（UTC）；新建未提问时为 null。 */
    private LocalDateTime lastMessageAt;

    @TableLogic(value = "0", delval = "id")
    private Long deleted;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
