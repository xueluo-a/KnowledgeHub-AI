package com.knowledgehub.conversation.rag;

import com.knowledgehub.conversation.config.ChatProperties;
import com.knowledgehub.retrieval.search.SearchHit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 把检索结果裁剪、编号成可以喂给模型的上下文。
 *
 * 做三件事，每一件都对应一个真实的失败模式：
 *
 * 1) 条数上限（maxContextChunks）：
 *    召回 10 条只取前 8 条。有些文档切出来的 chunk 极短（目录、表格碎片、页眉），
 *    10 条加起来字符数远不到预算，字符上限根本不触发，但 10 条弱相关内容
 *    会显著稀释模型对前几条的注意力。条数上限是"注意力预算"，
 *    字符上限是"token 预算"，两者防的不是同一个问题，所以两个都要有。
 *
 * 2) 字符预算（maxContextChars）：
 *    按相关度降序累加，一旦放不下就**停止**（而不是跳过这条继续尝试后面的）。
 *    选"停止"而不是"跳过"的理由：结果已按相关度降序，被跳过的位置后面
 *    只会更不相关；如果允许跳过，上下文里的来源会变成"高相关 + 中相关 + 低相关"
 *    这种不连续的组合，模型更难判断哪条才是重点，而我们的收益只是多塞进半条内容。
 *    代价是：一条特别长的 chunk 会"挡住"它后面的所有内容。这在实践中不是问题——
 *    第 6 周的切分参数 maxChars=1200，而预算默认 6000，单条远不可能吃掉全部预算。
 *
 * 3) 编号（citationNo）：
 *    按最终进入上下文的顺序从 1 连续编号。**编号必须在裁剪之后才分配**。
 *    如果先按召回顺序编号再裁剪，裁剪掉一部分就会出现"上下文里只有 [1][3][5]"，
 *    模型很可能照着这些不连续编号去引用，而人看着 [5] 却找不到对应的第五条。
 *
 * 单条超预算的兜底（为什么不能简单地"全放不下就返回空"）：
 *   如果 maxContextChars 被配置得很小（小于单条 chunk 的长度），按"停止"规则
 *   会得到空上下文 → 走 NO_CONTEXT 拒答 → 用户看到"知识库里没有相关内容"，
 *   而事实上明明召回到了高度相关的一条。这是配置错误伪装成业务结论，最难排查。
 *   所以第一条无论如何都会进入上下文，必要时截断到预算长度并补省略号。
 *   截断只影响 prompt，落库的 quote_text 用的仍是 hit.content() 原文
 *   （理由见 ContextSnippet 的类注释）。
 */
@Component
public class ContextAssembler {

    private static final Logger log = LoggerFactory.getLogger(ContextAssembler.class);

    /** 截断时补的标记。用单个字符而不是 "[...]"：后者会被误认为引用标记的一部分。 */
    private static final String TRUNCATION_MARK = "…";

    private final ChatProperties properties;

    public ContextAssembler(ChatProperties properties) {
        this.properties = properties;
    }

    /**
     * @param hits 检索结果，必须已按相关度降序（RetrievalService 保证）
     * @return 结构化上下文；hits 为空或全为 null 内容时返回 {@link AssembledContext#empty()}
     */
    public AssembledContext assemble(List<SearchHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return AssembledContext.empty();
        }

        ChatProperties.Rag rag = properties.getRag();
        int maxChunks = rag.getMaxContextChunks();
        int maxChars = rag.getMaxContextChars();

        List<ContextSnippet> snippets = new ArrayList<>(Math.min(hits.size(), maxChunks));
        int totalChars = 0;

        for (SearchHit hit : hits) {
            if (snippets.size() >= maxChunks) {
                // 条数到顶，后面的一条都不再看。
                break;
            }

            String content = hit.content();
            if (content == null || content.isBlank()) {
                // 空的 chunk 不进上下文：让模型看到一堆空编号块，它只会更困惑。
                // 跳过但不 break —— 空 chunk 是数据问题，不该连累后面正常的内容。
                // 它会计入 dropped（末尾用减法算），这个数字变大说明切分或索引写入有问题。
                continue;
            }

            int remaining = maxChars - totalChars;
            if (content.length() > remaining) {
                if (snippets.isEmpty() && maxChars > 0) {
                    // 见类注释：第一条必须进上下文，否则"召回到了一条"会被误报成"没召回"。
                    String truncated = truncate(content, maxChars);
                    snippets.add(new ContextSnippet(1, truncated, hit));
                    totalChars += truncated.length();
                    log.warn("single chunk exceeds context budget, truncated: chunkId={}, "
                                    + "chunkLength={}, budget={}. "
                                    + "Check knowledgehub.chat.rag.max-context-chars (chunk max is 1200)",
                            hit.chunkId(), content.length(), maxChars);
                }
                // 预算耗尽：本条及之后的所有结果全部放弃。
                // 这里必须是 break 而不是 continue —— 见类注释第 2 点，
                // 跳过会让上下文变成"高相关 + 中相关 + 低相关"的不连续组合。
                break;
            }

            snippets.add(new ContextSnippet(snippets.size() + 1, content, hit));
            totalChars += content.length();
        }

        // dropped 用减法算，而不是在循环里累加：循环有 break、有 continue、
        // 还有"空内容跳过"三类出口，逐处累加总会漏一处。
        // 减法只有一个定义，与上面所有分支解耦。
        int dropped = hits.size() - snippets.size();

        log.debug("context assembled: hits={}, used={}, dropped={}, totalChars={}, budget={}",
                hits.size(), snippets.size(), dropped, totalChars, maxChars);

        return new AssembledContext(snippets, totalChars, dropped);
    }

    /**
     * 截断到不超过 budget 个字符，末尾补省略号。
     *
     * 省略号算在预算内（截 budget-1 个字符再补一个），而不是额外加：
     * 否则实际长度会超出预算 1 个字符，"不超过预算"这条不变量就不再成立，
     * 而它一旦不成立，后面所有按预算做的估算都不可信。
     */
    private static String truncate(String content, int budget) {
        if (budget <= 0) {
            // 预算被配成 0 或负数：调用方（ChatConfig 启动校验）已在 min 上挡过，
            // 这里只做不抛异常的兜底，返回空串让后续按"空上下文"处理。
            return "";
        }
        if (content.length() <= budget) {
            return content;
        }
        if (budget == 1) {
            return TRUNCATION_MARK;
        }
        return content.substring(0, budget - 1) + TRUNCATION_MARK;
    }
}
