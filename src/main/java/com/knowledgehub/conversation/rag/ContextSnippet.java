package com.knowledgehub.conversation.rag;

import com.knowledgehub.retrieval.search.SearchHit;

/**
 * 编号化之后的一条上下文片段：模型看到的 [n] 与它指向的真实 chunk。
 *
 * 为什么编号要单独成一个字段，而不是"用列表下标当编号"：
 *   列表下标从 0 开始，而回答里的引用标记是 [1] 起。这两者的换算如果散落在
 *   "拼 prompt 时 +1、校验引用时 -1"的多个位置，总有一处会漏。
 *   把编号和内容绑成一个对象，任何一处需要 [n] 的地方都直接读 citationNo，
 *   不存在换算，也就没有换算错误。
 *
 * 为什么 text 与 hit.content 分成两个字段：
 *   text 是"实际拼进 prompt 的正文"，可能因为字符预算被截断过；
 *   hit 是"召回时的原始结果"，落库的 quote_text 必须用它。
 *   如果只留一个字段，就必须在"拼 prompt 时用截断版、落库时用原文"之间做选择——
 *   要么 prompt 超预算，要么引用展示的是被截过的文本（用户核对原文时对不上）。
 *   两个字段各司其职，两条路径互不影响。
 *
 * 为什么持有整个 SearchHit 而不是只留 content：
 *   引用落库还需要 chunkId / documentId / kbId / documentName / chunkIndex / 页码 / score。
 *   这些字段此刻都在手上，如果只留 content，后面就要按 chunkId 回查数据库
 *   （一次回答最多 8 次往返，或一次 IN + 内存拼装），纯属自找。
 *
 * @param citationNo 回答里该片段的编号，从 1 开始，与列表顺序一致
 * @param text       实际拼进 prompt 的正文（正常情况下等于 hit.content()）
 * @param hit        召回结果原始对象（落库引用时用它取原文与定位信息）
 */
public record ContextSnippet(int citationNo, String text, SearchHit hit) {

    /** 是否有页码信息（仅 PDF 有）。用于在 prompt 里标注出处。 */
    public boolean hasPage() {
        return hit.pageStart() != null;
    }

    /**
     * 页码描述。非 PDF 返回空串（调用方据此决定要不要拼括号）。
     *
     * pageStart == pageEnd 时只写一个数字：一份表格跨"3-3 页"这种表述没有必要，
     * 而且会让模型误以为这是某种区间语义。
     */
    public String pageLabel() {
        if (!hasPage()) {
            return "";
        }
        Integer start = hit.pageStart();
        Integer end = hit.pageEnd();
        if (end == null || end.equals(start)) {
            return "第 " + start + " 页";
        }
        return "第 " + start + "-" + end + " 页";
    }
}
