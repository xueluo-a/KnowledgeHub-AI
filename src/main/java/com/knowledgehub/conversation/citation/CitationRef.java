package com.knowledgehub.conversation.citation;

import com.knowledgehub.conversation.enums.RefusalReason;
import com.knowledgehub.conversation.rag.ContextSnippet;

import java.util.List;

/**
 * 校验通过的一条引用：编号 + 它指向的上下文片段。
 *
 * 为什么不是直接产出 MessageSource 实体：
 *   MessageSource 需要 message_id，而它要等"这条 message 插入之后"才存在
 *   （自增主键回填）。如果在这里就先造一个 messageId 为 null 的实体，
 *   就产生了一个"字段不完整的实体"在层间传递——这类对象一旦被误落库
 *   会写入 message_id=0 的孤儿行（外键会拦住，但错误信息指向数据库而不是代码）。
 *   用 CitationRef 这一层中间对象，实体只在 ChatService 里、在拿到 messageId 之后
 *   一次性构造完整。代价是多一个类，收益是"实体永远完整"这条约束不靠自觉维持。
 *
 * @param citationNo 回答里出现的编号
 * @param snippet    该编号在本轮上下文里指向的片段
 */
public record CitationRef(int citationNo, ContextSnippet snippet) {
}
