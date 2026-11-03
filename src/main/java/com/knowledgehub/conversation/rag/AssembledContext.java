package com.knowledgehub.conversation.rag;

import java.util.List;

/**
 * 组装好的上下文：本轮真正要喂给模型的片段 + 几个用于观测的数字。
 *
 * 为什么返回值不是"字符串"：
 *   拼成字符串之后就只剩"一段文字"，再也回答不了这几个问题：
 *   这次用了几个来源？哪个来源被用了？某条引用编号到底指向哪条 chunk？
 *   而引用校验必须回答最后那个问题。所以上下文在内存里一直是结构化列表，
 *   直到 RagPromptBuilder 拼 system prompt 的那一刻才变成字符串。
 *
 * droppedCount 为什么也带出来：
 *   它等于"召回了但因为预算没放进去"的条数。这个数字长期大于 0 意味着
 *   两种可能：知识库内容普遍偏长（该调大 maxContextChars），
 *   或者 topK 调得过大（召回了一堆排不进上下文的尾部结果，白花检索算力）。
 *   只打日志不返回也能看，但返回出来才能落进 messages 表做趋势分析。
 *
 * @param snippets     按相关度降序、编号从 1 连续递增的片段
 * @param totalChars   snippets 里 text 的总字符数（不含 prompt 模板本身）
 * @param droppedCount 召回但未放进上下文的条数（条数上限或字符预算导致的）
 */
public record AssembledContext(
        List<ContextSnippet> snippets,
        int totalChars,
        int droppedCount) {

    public AssembledContext {
        snippets = List.copyOf(snippets);
    }

    /** 空上下文：检索无召回时用它，后续会走 NO_CONTEXT 拒答。 */
    public static AssembledContext empty() {
        return new AssembledContext(List.of(), 0, 0);
    }

    public boolean isEmpty() {
        return snippets.isEmpty();
    }

    public int size() {
        return snippets.size();
    }
}
