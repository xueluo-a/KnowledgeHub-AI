package com.knowledgehub.conversation.rag;

import com.knowledgehub.conversation.config.ChatProperties;
import com.knowledgehub.retrieval.search.SearchHit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 上下文组装的单元测试。
 *
 * 这个类的每条规则都是"错了不报错、只是答案变差"的类型：
 *   条数上限没生效 → 上下文被弱相关内容稀释；
 *   字符预算没生效 → 请求超过模型窗口，上游返回 400（错误信息还看不出是上下文太长）；
 *   编号在裁剪前分配 → 上下文里出现 [1][3][5] 这种空洞编号，模型照着引用、人对不上；
 *   单条超预算时返回空 → 明明召回到了相关内容，却表现为"知识库里没有"。
 * 所以它们必须逐条断言，而不是靠"整体看起来对"。
 */
class ContextAssemblerTest {

    /** 10 个字符的定长内容，方便手算预算。 */
    private static final String TEN = "0123456789";

    private static ChatProperties properties(int maxChunks, int maxChars) {
        ChatProperties properties = new ChatProperties();
        properties.getRag().setMaxContextChunks(maxChunks);
        properties.getRag().setMaxContextChars(maxChars);
        return properties;
    }

    private static SearchHit hit(long chunkId, String content) {
        return new SearchHit(chunkId, 100L, 10L, "手册.pdf", (int) chunkId,
                content, 2, 2, 0.5d);
    }

    @Test
    @DisplayName("没有召回时返回空上下文")
    void emptyHitsProduceEmptyContext() {
        ContextAssembler assembler = new ContextAssembler(properties(8, 6000));

        assertThat(assembler.assemble(List.of()).isEmpty()).isTrue();
        assertThat(assembler.assemble(null).isEmpty()).isTrue();
    }

    @Test
    @DisplayName("条数上限：超出部分计入 dropped，编号仍然连续从 1 开始")
    void chunkCapIsApplied() {
        ContextAssembler assembler = new ContextAssembler(properties(3, 6000));
        List<SearchHit> hits = IntStream.rangeClosed(1, 5)
                .mapToObj(id -> hit(id, "内容" + id))
                .toList();

        AssembledContext context = assembler.assemble(hits);

        assertThat(context.size()).isEqualTo(3);
        assertThat(context.droppedCount()).isEqualTo(2);
        // 编号必须是 1,2,3 —— 而不是召回顺序里的 1,2,3,4,5 被裁掉两个
        assertThat(context.snippets()).extracting(ContextSnippet::citationNo)
                .containsExactly(1, 2, 3);
        assertThat(context.snippets()).extracting(snippet -> snippet.hit().chunkId())
                .containsExactly(1L, 2L, 3L);
    }

    @Test
    @DisplayName("字符预算：放不下就停止，不跳过（保持相关度前缀连续）")
    void charBudgetStopsInsteadOfSkipping() {
        // 预算 25、每条 10 字符：前两条刚好 20，第三条会到 30 → 停止。
        ContextAssembler assembler = new ContextAssembler(properties(10, 25));
        List<SearchHit> hits = IntStream.rangeClosed(1, 5)
                .mapToObj(id -> hit(id, TEN))
                .toList();

        AssembledContext context = assembler.assemble(hits);

        assertThat(context.size()).isEqualTo(2);
        assertThat(context.totalChars()).isEqualTo(20);
        assertThat(context.droppedCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("字符预算：跳过空内容但不因此中断")
    void blankContentIsSkippedWithoutStopping() {
        ContextAssembler assembler = new ContextAssembler(properties(10, 10));
        List<SearchHit> hits = List.of(hit(1, "   "), hit(2, TEN));

        AssembledContext context = assembler.assemble(hits);

        // 空 chunk 是数据问题，不该连累后面正常的内容
        assertThat(context.size()).isEqualTo(1);
        assertThat(context.snippets().get(0).hit().chunkId()).isEqualTo(2L);
        assertThat(context.totalChars()).isEqualTo(10);
        assertThat(context.droppedCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("单条超预算：第一条必须进上下文，且截断后长度不超过预算")
    void singleOversizedChunkIsTruncatedIntoContext() {
        ContextAssembler assembler = new ContextAssembler(properties(8, 20));
        List<SearchHit> hits = List.of(hit(1, "a".repeat(100)));

        AssembledContext context = assembler.assemble(hits);

        // 关键断言：不是空上下文。返回空会让上游走 NO_CONTEXT 拒答，
        // 而"知识库里没有相关内容"是个错误的产品结论——我们明明召回了一条。
        assertThat(context.size()).isEqualTo(1);
        assertThat(context.snippets().get(0).text()).hasSize(20);
        assertThat(context.snippets().get(0).text()).endsWith("…");
        // 截断不影响 hit：落库的 quote_text 用的是原始全文
        assertThat(context.snippets().get(0).hit().content()).hasSize(100);
    }

    @Test
    @DisplayName("单条超预算时，后续结果不再尝试")
    void oversizedFirstChunkStopsTheRest() {
        ContextAssembler assembler = new ContextAssembler(properties(8, 20));
        List<SearchHit> hits = List.of(hit(1, "a".repeat(100)), hit(2, "12345"));

        AssembledContext context = assembler.assemble(hits);

        assertThat(context.size()).isEqualTo(1);
        assertThat(context.droppedCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("PDF 页码：单页只写一个数字，跨页写区间")
    void pageLabelFormatting() {
        ContextSnippet singlePage = new ContextSnippet(1, "x",
                new SearchHit(1L, 100L, 10L, "a.pdf", 0, "x", 3, 3, 1.0d));
        ContextSnippet multiPage = new ContextSnippet(1, "x",
                new SearchHit(2L, 100L, 10L, "a.pdf", 0, "x", 3, 5, 1.0d));
        ContextSnippet noPage = new ContextSnippet(1, "x",
                new SearchHit(3L, 100L, 10L, "a.docx", 0, "x", null, null, 1.0d));

        assertThat(singlePage.pageLabel()).isEqualTo("第 3 页");
        assertThat(multiPage.pageLabel()).isEqualTo("第 3-5 页");
        assertThat(noPage.hasPage()).isFalse();
        assertThat(noPage.pageLabel()).isEmpty();
    }
}
