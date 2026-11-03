package com.knowledgehub.conversation.citation;

import com.knowledgehub.conversation.enums.RefusalReason;
import com.knowledgehub.conversation.rag.ContextSnippet;

import java.util.List;

/**
 * 引用校验的结果：要么"通过 + 一组引用"，要么"拒答 + 原因"。
 *
 * 为什么 rejections 与 refusal 同时存在（既有弃用编号、又有拒答原因）：
 *   两者是不同事实。refusal 非空表示"整条回答不可信，不采用"；
 *   unknownNumbers 表示"模型标了一些不存在的编号"，它可以在 refusal 为空时也非空
 *   （部分引用合法、部分越界）。把部分越界单独记下来，是为了第 10 周
 *   评测能回答"模型幻觉编号的频率有多高"——如果只按"全部越界才拒答"处理，
 *   部分越界会完全静默，而它恰恰是最常见的形态。
 *
 * @param refs           校验通过的引用，按首次出现顺序；拒答时为空
 * @param refusal        拒答原因；null 表示回答可用
 * @param unknownNumbers 模型标注了但上下文里不存在的编号（可能为空）
 */
public record CitationBinding(
        List<CitationRef> refs,
        RefusalReason refusal,
        List<Integer> unknownNumbers) {

    public CitationBinding {
        refs = List.copyOf(refs);
        unknownNumbers = List.copyOf(unknownNumbers);
    }

    /** 可用：有至少一条合法引用。 */
    public static CitationBinding accepted(List<CitationRef> refs, List<Integer> unknownNumbers) {
        return new CitationBinding(refs, null, unknownNumbers);
    }

    /** 拒答：没有一条合法引用。 */
    public static CitationBinding refused(RefusalReason reason, List<Integer> unknownNumbers) {
        return new CitationBinding(List.of(), reason, unknownNumbers);
    }

    public boolean isRefused() {
        return refusal != null;
    }
}
