package com.knowledgehub.conversation.citation;

import com.knowledgehub.conversation.enums.RefusalReason;
import com.knowledgehub.conversation.rag.AssembledContext;
import com.knowledgehub.conversation.rag.ContextSnippet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 引用校验：把模型回答里的 [n] 落到本轮上下文上，并决定这个回答能不能用。
 *
 * 这是整个 RAG 链路上唯一有权说"这个回答不算数"的地方。它的判据只有一条：
 * **回答里的引用必须指得到本轮真实存在的片段**。
 *
 * 为什么不用"回答里有没有'无法回答'字样"作为拒答判据：
 *   那是对模型措辞的依赖，不可靠——模型完全可能一边说"资料不足"一边编一段结论。
 *   而"引用能不能落到真实片段"是客观事实，与措辞无关。
 *   换句话说：我们不相信模型说自己可靠，我们检查它的来源。
 *
 * 三种拒答的界线（为什么是这三种，不是更多）：
 *   NO_CITATION    一个 [n] 都没有。说明它在用自己的知识作答——最危险的一类，
 *                  因为这类回答往往读起来最通顺。
 *   INVALID_CITATION 标了编号，但没有一个是合法编号。典型的幻觉编号。
 *   NO_CONTEXT     上下文本来就是空的。正常路径下不会走到这里（上游已拒答），
 *                  保留这个分支是为了"万一上游漏判"时仍然给出正确原因，
 *                  而不是把一次没有材料的调用误报成模型的问题。
 *
 * 部分越界为什么不算拒答（只记录）：
 *   回答里 [1][2] 合法、[7] 越界，这条回答的主体仍然有据可查。
 *   若因此整条拒答，会把"偶发的一个幻觉编号"放大成"整个问题答不上来"，
 *   用户体验的损失大于收益。所以采用合法部分、丢掉越界编号，
 *   同时把越界编号返回出去（落日志 + 供评测统计幻觉率）。
 *   代价是：回答正文里仍留着一个指向不存在的 [7]。
 *   这是刻意的取舍——前端渲染"来源"时只按 message_sources 渲染，
 *   用户在来源列表里看不到 7，也点不进去；而 [7] 这个角标本身
 *   会在前端按"无对应来源"样式降级显示。比起撕掉整段回答，这个瑕疵更可接受。
 */
@Component
public class CitationBinder {

    private static final Logger log = LoggerFactory.getLogger(CitationBinder.class);

    private final CitationExtractor extractor;

    public CitationBinder(CitationExtractor extractor) {
        this.extractor = extractor;
    }

    /**
     * @param answer  模型回答全文
     * @param context 本轮上下文（引用编号的唯一合法来源）
     * @return 通过（含部分越界）或拒答
     */
    public CitationBinding bind(String answer, AssembledContext context) {
        List<Integer> numbers = extractor.extract(answer);

        if (context.isEmpty()) {
            // 防御性分支：没有材料就不该有合法引用。
            // 到这里说明上游漏了"无召回直接拒答"，所以原因记为 NO_CONTEXT 而不是
            // NO_CITATION —— 前者指向"检索没召回"，后者指向"模型没标引用"，
            // 把配置问题归到模型头上会让排查方向完全错。
            log.warn("citation bind called with empty context: answerLength={}, markers={}",
                    answer == null ? 0 : answer.length(), numbers);
            return CitationBinding.refused(RefusalReason.NO_CONTEXT, numbers);
        }

        Map<Integer, ContextSnippet> byCitationNo = new HashMap<>(context.size() * 2);
        for (ContextSnippet snippet : context.snippets()) {
            byCitationNo.put(snippet.citationNo(), snippet);
        }

        List<CitationRef> refs = new ArrayList<>(numbers.size());
        List<Integer> unknown = new ArrayList<>();
        for (Integer number : numbers) {
            ContextSnippet snippet = byCitationNo.get(number);
            if (snippet == null) {
                unknown.add(number);
            } else {
                refs.add(new CitationRef(number, snippet));
            }
        }

        if (refs.isEmpty()) {
            RefusalReason reason = numbers.isEmpty()
                    ? RefusalReason.NO_CITATION
                    : RefusalReason.INVALID_CITATION;
            log.info("answer refused: reason={}, contextSize={}, markers={}, answerLength={}",
                    reason, context.size(), numbers, answer == null ? 0 : answer.length());
            return CitationBinding.refused(reason, unknown);
        }

        if (!unknown.isEmpty()) {
            // 不拒答，但一定要留痕：这个数字变大意味着模型开始编编号，
            // 是引用准确率劣化的第一信号。
            log.warn("partial invalid citations dropped: unknown={}, valid={}, contextSize={}",
                    unknown, refs.size(), context.size());
        }

        return CitationBinding.accepted(refs, unknown);
    }
}
