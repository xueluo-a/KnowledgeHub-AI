package com.knowledgehub.conversation.citation;

import com.knowledgehub.conversation.enums.RefusalReason;
import com.knowledgehub.conversation.rag.AssembledContext;
import com.knowledgehub.conversation.rag.ContextSnippet;
import com.knowledgehub.retrieval.search.SearchHit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 引用校验的单元测试。
 *
 * 这是全链路里唯一有权说"这个回答不算数"的地方，所以三种拒答
 * 与"部分越界"的界线必须逐个断言——界线一旦模糊，
 * 要么放过编造来源的回答，要么把正常回答撕掉。
 */
class CitationBinderTest {

    private final CitationBinder binder = new CitationBinder(new CitationExtractor());

    private static SearchHit hit(long chunkId, String documentName) {
        return new SearchHit(chunkId, 100L + chunkId, 10L, documentName,
                (int) chunkId, "原文-" + chunkId, 1, 1, 0.9d);
    }

    /** 按顺序编号 1..n 的上下文。 */
    private static AssembledContext context(int size) {
        List<ContextSnippet> snippets = new ArrayList<>(size);
        for (int i = 1; i <= size; i += 1) {
            snippets.add(new ContextSnippet(i, "原文-" + i, hit(i, "doc" + i + ".pdf")));
        }
        return new AssembledContext(snippets, size * 10, 0);
    }

    @Test
    @DisplayName("全部引用合法：通过，且按出现顺序返回")
    void allValidCitationsAreAccepted() {
        CitationBinding binding = binder.bind("结论 [2]，补充 [1]。", context(3));

        assertThat(binding.isRefused()).isFalse();
        assertThat(binding.refs()).extracting(CitationRef::citationNo).containsExactly(2, 1);
        assertThat(binding.unknownNumbers()).isEmpty();
        // 编号 -> chunk 的映射必须准确：这是"点开来源看到对的文档"的唯一保证
        assertThat(binding.refs().get(0).snippet().hit().chunkId()).isEqualTo(2L);
        assertThat(binding.refs().get(1).snippet().hit().chunkId()).isEqualTo(1L);
    }

    @Test
    @DisplayName("一个引用都没有：NO_CITATION 拒答")
    void answerWithoutCitationIsRefused() {
        CitationBinding binding = binder.bind("这是个没有任何来源标注的回答。", context(3));

        assertThat(binding.isRefused()).isTrue();
        assertThat(binding.refusal()).isEqualTo(RefusalReason.NO_CITATION);
        assertThat(binding.refs()).isEmpty();
        assertThat(binding.unknownNumbers()).isEmpty();
    }

    @Test
    @DisplayName("引用全部越界：INVALID_CITATION 拒答，并记录越界编号")
    void allInvalidCitationsAreRefused() {
        // 上下文只有 3 条，模型写了 [7][9] —— 典型的幻觉编号
        CitationBinding binding = binder.bind("结论 [7]，补充 [9]。", context(3));

        assertThat(binding.isRefused()).isTrue();
        assertThat(binding.refusal()).isEqualTo(RefusalReason.INVALID_CITATION);
        assertThat(binding.refs()).isEmpty();
        assertThat(binding.unknownNumbers()).containsExactly(7, 9);
    }

    @Test
    @DisplayName("部分越界：保留合法部分，越界编号只记录不拒答")
    void partialInvalidCitationsKeepValidOnes() {
        CitationBinding binding = binder.bind("结论 [1]，补充 [7]。", context(3));

        // 关键取舍：主体有据可查的回答不该因为一个幻觉编号被整条撕掉。
        // 代价是正文里留着一个指向不存在的 [7]，由前端按"无对应来源"降级显示。
        assertThat(binding.isRefused()).isFalse();
        assertThat(binding.refs()).extracting(CitationRef::citationNo).containsExactly(1);
        assertThat(binding.unknownNumbers()).containsExactly(7);
    }

    @Test
    @DisplayName("重复引用同一编号：通过，且只产出一条引用")
    void duplicateCitationProducesSingleRef() {
        // 唯一的 (message_id, citation_no) 索引要求这里必须去重，
        // 否则批量插入会抛 Duplicate entry，整条回答落不了库。
        CitationBinding binding = binder.bind("先说 [1]，再说 [1]，还是 [1]。", context(3));

        assertThat(binding.refs()).hasSize(1);
        assertThat(binding.refs().get(0).citationNo()).isEqualTo(1);
    }

    @Test
    @DisplayName("上下文为空时归因为 NO_CONTEXT，而不是模型没标引用")
    void emptyContextIsAttributedToRetrieval() {
        CitationBinding binding = binder.bind("随便一段回答", AssembledContext.empty());

        // 归因很重要：NO_CONTEXT 指向"检索没召回"，NO_CITATION 指向"模型没标引用"。
        // 把配置问题归到模型头上，排查方向会完全跑偏。
        assertThat(binding.refusal()).isEqualTo(RefusalReason.NO_CONTEXT);
    }

    @Test
    @DisplayName("边界编号：1 与 n 都算合法，n+1 算越界")
    void boundaryNumbers() {
        CitationBinding atEdges = binder.bind("首 [1] 尾 [4]。", context(4));
        CitationBinding beyond = binder.bind("越界 [5]。", context(4));

        assertThat(atEdges.isRefused()).isFalse();
        assertThat(atEdges.refs()).hasSize(2);
        assertThat(beyond.isRefused()).isTrue();
        assertThat(beyond.unknownNumbers()).containsExactly(5);
    }

    @Test
    @DisplayName("引用集合的不可变性：外部拿到的列表不能被改")
    void bindingListsAreImmutable() {
        CitationBinding binding = binder.bind("结论 [1]。", context(2));

        // record 的防御性拷贝：调用方若把 refs 当成可变列表，会在"补一个引用"
        // 这种看似无害的操作里改到校验结果本身。
        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> binding.refs().add(
                        new CitationRef(2, new ContextSnippet(2, "x", hit(2, "d")))))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
