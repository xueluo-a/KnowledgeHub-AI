package com.knowledgehub.conversation.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * message_sources 表映射：一条回答对哪些原文片段负责。
 *
 * 这张表是"不许编造来源"的物理落地。模型在回答里只写 [n] 编号，
 * 文档名、原文、页码全部由服务端从召回结果里填——模型连编造来源的字段都碰不到。
 *
 * quoteText 拷的是 chunk 原文，不是模型复述的内容：
 *   引用展示的目的是让用户核对原文。如果存模型生成的引文，就把可信度建立在
 *   "模型没有改写原文"这个假设上，而这个假设在长文本上经常不成立。
 *
 * documentName / kbId / documentId 都是冗余：
 *   - documentName 是快照，文档改名后历史回答仍显示当时的名字（引用是对当时原文的承诺）；
 *   - documentId / kbId 是为了渲染引用时不 join documents / knowledge_bases，
 *     一条回答最多 8 个引用，join 两次的成本不高，但"打开原文"按钮需要 documentId，
 *     而按 kbId 统计"哪些库被引用得最多"是第 10 周评测要用的维度。
 *
 * 没有 deleted 列：引用片段随消息一起不可见，理由与 messages 相同。
 */
@Getter
@Setter
@TableName("message_sources")
public class MessageSource {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long messageId;

    /** 引用编号 n，对应回答正文里的 [n]，从 1 开始。(message_id, citation_no) 上有唯一索引。 */
    private Integer citationNo;

    private Long chunkId;

    private Long documentId;

    private Long kbId;

    private String documentName;

    private Integer chunkIndex;

    /** 仅 PDF 非空。 */
    private Integer pageStart;

    /** 仅 PDF 非空。 */
    private Integer pageEnd;

    /** 被引用 chunk 的真实原文快照。 */
    private String quoteText;

    /** 本次检索里该 chunk 的分数。量纲随检索模式变化，仅供评测与排障。 */
    private Double score;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
