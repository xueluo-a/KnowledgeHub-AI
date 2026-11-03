package com.knowledgehub.retrieval.search;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RRF 融合的单元测试。
 *
 * 为什么这一层必须测得很细：融合公式是混合检索里唯一"容易被写错但不报错"的部分——
 * 写成 1/(k+rank) 还是 rank/(k+rank)、rank 从 0 还是 1 开始，结果都会"看起来像那么回事"，
 * 但排序会悄悄错掉。这些用例把分数算出来做精确断言，比"结果不为空"有意义得多。
 */
class RrfFusionTest {

    private static final int K = 60;

    @Test
    @DisplayName("两路都命中的 chunk：分数是两项之和，且排在最前")
    void fusedScoreIsSumOfBothRoutes() {
        // 关键词：A 第 1、B 第 2
        // 向量：  B 第 1、C 第 2
        List<SearchHit> keyword = List.of(hit(1L, 9.9), hit(2L, 8.8));
        List<SearchHit> vector = List.of(hit(2L, 0.9), hit(3L, 0.8));

        List<SearchHit> fused = RrfFusion.fuse(keyword, vector, K, 10);

        assertThat(fused).extracting(SearchHit::chunkId).containsExactly(2L, 1L, 3L);

        double expectedB = 1.0 / (K + 2) + 1.0 / (K + 1); // 关键词第 2 + 向量第 1
        double expectedA = 1.0 / (K + 1);                  // 只在关键词里，第 1
        double expectedC = 1.0 / (K + 2);                  // 只在向量里，第 2

        assertThat(fused.get(0).score()).isCloseTo(expectedB, within());
        assertThat(fused.get(1).score()).isCloseTo(expectedA, within());
        assertThat(fused.get(2).score()).isCloseTo(expectedC, within());
    }

    @Test
    @DisplayName("只在单路出现的 chunk 不会被丢弃")
    void keepsHitsFromSingleRoute() {
        List<SearchHit> fused = RrfFusion.fuse(
                List.of(hit(1L, 5.0)),
                List.of(hit(2L, 0.5)),
                K, 10);

        assertThat(fused).extracting(SearchHit::chunkId).containsExactlyInAnyOrder(1L, 2L);
        // 两路各自只有第 1 名，分数应当完全相同 —— 这体现了 RRF 只用名次、不用原始分
        assertThat(fused.get(0).score()).isEqualTo(fused.get(1).score());
    }

    @Test
    @DisplayName("原始分数不参与融合：BM25 的 9.9 与余弦的 0.9 一视同仁")
    void ignoresRawScores() {
        List<SearchHit> highScoreKeyword = RrfFusion.fuse(
                List.of(hit(1L, 1000.0), hit(2L, 0.1)),
                List.of(),
                K, 10);
        List<SearchHit> lowScoreKeyword = RrfFusion.fuse(
                List.of(hit(1L, 0.2), hit(2L, 0.1)),
                List.of(),
                K, 10);

        assertThat(highScoreKeyword).extracting(SearchHit::score)
                .containsExactlyElementsOf(
                        lowScoreKeyword.stream().map(SearchHit::score).toList());
    }

    @Test
    @DisplayName("topK 截断：融合后只保留前 topK 条")
    void truncatesToTopK() {
        List<SearchHit> keyword = List.of(hit(1L, 3), hit(2L, 2), hit(3L, 1));
        List<SearchHit> vector = List.of(hit(4L, 3), hit(5L, 2), hit(6L, 1));

        List<SearchHit> fused = RrfFusion.fuse(keyword, vector, K, 4);

        assertThat(fused).hasSize(4);
        // 每路的前两名（1、2、4、5）分数高于第 3 名（3、6），截断后应剩下它们
        assertThat(fused).extracting(SearchHit::chunkId)
                .containsExactlyInAnyOrder(1L, 2L, 4L, 5L);
    }

    @Test
    @DisplayName("分数相同时按 chunkId 升序，保证结果可复现")
    void tieBreaksByChunkId() {
        // 每路各给两个不同的 chunk，且两路的 rank 相同 → 分数两两相等
        List<SearchHit> keyword = List.of(hit(20L, 1), hit(40L, 1));
        List<SearchHit> vector = List.of(hit(10L, 1), hit(30L, 1));

        List<SearchHit> fused = RrfFusion.fuse(keyword, vector, K, 10);

        // 第 1 名（20、10）分数相同 → 10 在前；第 2 名（40、30）相同 → 30 在前
        assertThat(fused).extracting(SearchHit::chunkId).containsExactly(10L, 20L, 30L, 40L);
    }

    @Test
    @DisplayName("k 越小，名次差异被放大得越明显")
    void smallerKAmplifiesRankGap() {
        List<SearchHit> keyword = List.of(hit(1L, 3), hit(2L, 2));

        List<SearchHit> withK0 = RrfFusion.fuse(keyword, List.of(), 1, 10);
        List<SearchHit> withK60 = RrfFusion.fuse(keyword, List.of(), 60, 10);

        double gapK0 = withK0.get(0).score() - withK0.get(1).score();
        double gapK60 = withK60.get(0).score() - withK60.get(1).score();

        assertThat(gapK0).isGreaterThan(gapK60);
    }

    @Test
    @DisplayName("两路都为空时返回空列表，不抛异常")
    void emptyInputs() {
        assertThat(RrfFusion.fuse(List.of(), List.of(), K, 10)).isEmpty();
    }

    @Test
    @DisplayName("非法参数直接失败：k 或 topK <= 0 是编码错误，不该被静默容忍")
    void rejectsIllegalArguments() {
        assertThatThrownBy(() -> RrfFusion.fuse(List.of(), List.of(), 0, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RrfFusion.fuse(List.of(), List.of(), 60, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RrfFusion.single(List.of(), 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("single：单路结果只做截断，不改分数、不改顺序")
    void singleOnlyTruncates() {
        List<SearchHit> hits = List.of(hit(1L, 7.7), hit(2L, 5.5), hit(3L, 3.3));

        List<SearchHit> truncated = RrfFusion.single(hits, 2);

        assertThat(truncated).extracting(SearchHit::chunkId).containsExactly(1L, 2L);
        assertThat(truncated.get(0).score()).isEqualTo(7.7);
    }

    private static org.assertj.core.data.Offset<Double> within() {
        return org.assertj.core.data.Offset.offset(1e-12);
    }

    private static SearchHit hit(long chunkId, double score) {
        return new SearchHit(chunkId, 100L, 200L, "doc.md", 0, "content", null, null, score);
    }
}
