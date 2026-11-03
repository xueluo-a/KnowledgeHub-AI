package com.knowledgehub.evaluation.metric;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 排序指标的计算测试。
 *
 * 这个类不需要 Spring、不需要数据库、不需要 Docker——因为被测代码是纯函数。
 * 而这正是把它抽成纯函数的最大收益：这几个公式是本周唯一"算错了也不会抛异常"
 * 的地方（分母少一个、未命中被跳过、K 截断写成 k-1，全都只会让数字偏一点）。
 * 纯函数能把它们钉成"要么过、要么红"。
 *
 * 期望值全部是手算的，不是从实现里反推的。
 */
class RankingMetricsTest {

    @Test
    @DisplayName("Recall@k 的分母是相关 chunk 数，不是标注的证据条数")
    void recallUsesRelevantChunkCountAsDenominator() {
        // 排名里第 2、3 位是相关的，前 3 命中 2 个
        List<Long> ranked = List.of(9L, 1L, 2L, 3L);
        Set<Long> relevant = Set.of(1L, 2L, 3L);

        // 2/3，不是 2/4，也不是 2/2
        assertThat(RankingMetrics.recall(ranked, relevant, 3)).isEqualTo(2.0 / 3.0);
        assertThat(RankingMetrics.recall(ranked, relevant, 4)).isEqualTo(1.0);
    }

    @Test
    @DisplayName("两条证据落在同一个 chunk 时，相关集合只有 1 个元素，Recall 才可能到 1")
    void duplicateEvidenceCollapsesToOneChunk() {
        // 题集标了两条证据，但它们在同一块里 → 相关集合 = {1}
        List<Long> ranked = List.of(1L, 5L, 6L);
        Set<Long> relevant = Set.of(1L);

        assertThat(RankingMetrics.recall(ranked, relevant, 1)).isEqualTo(1.0);
    }

    @Test
    @DisplayName("k 大于召回条数时不越界（知识库只有两三篇文档是常见场景）")
    void kLargerThanResultSizeDoesNotThrow() {
        List<Long> ranked = List.of(1L);
        Set<Long> relevant = Set.of(1L);

        assertThat(RankingMetrics.hitCount(ranked, relevant, 10)).isEqualTo(1);
        assertThat(RankingMetrics.recall(ranked, relevant, 10)).isEqualTo(1.0);
        assertThat(RankingMetrics.firstRelevantRank(ranked, relevant, 10)).isEqualTo(1);
    }

    @Test
    @DisplayName("FirstRelevantRank 用 0 表示未命中，命中时从 1 开始")
    void firstRelevantRankUsesZeroForMiss() {
        List<Long> ranked = List.of(7L, 8L, 3L);
        Set<Long> relevant = Set.of(3L);

        assertThat(RankingMetrics.firstRelevantRank(ranked, relevant, 2)).isZero();
        assertThat(RankingMetrics.firstRelevantRank(ranked, relevant, 3)).isEqualTo(3);
        assertThat(RankingMetrics.firstRelevantRank(ranked, Set.of(99L), 3)).isZero();
    }

    @Test
    @DisplayName("未命中的题必须贡献 0 分，而不是从 MRR 分母里剔除")
    void missedCaseContributesZeroToMrr() {
        // 一题排第 1（RR=1.0），一题完全没命中（RR=0.0）
        double mrr = RankingMetrics.mean(List.of(
                RankingMetrics.reciprocalRank(1),
                RankingMetrics.reciprocalRank(0)));

        // 0.5 才对。如果未命中被"跳过"，会得到 1.0——
        // 那意味着命中率 50% 和命中率 100% 的系统 MRR 相同，指标失去区分能力。
        assertThat(mrr).isEqualTo(0.5);
    }

    @Test
    @DisplayName("没有可算的题时返回 NaN，而不是 0.0")
    void emptyMeanIsNaN() {
        // 0.0 会被读成"表现极差"，而真实含义是"没有数据"。两者在报告里必须可分辨。
        assertThat(RankingMetrics.mean(List.of())).isNaN();
        assertThat(RankingMetrics.toNullable(RankingMetrics.mean(List.of()))).isNull();
    }

    @Test
    @DisplayName("相关集合为空时 Recall 返回 0，不抛异常（一道坏标注不该中断整次评测）")
    void emptyRelevantGivesZeroRecall() {
        assertThat(RankingMetrics.recall(List.of(1L, 2L), Set.of(), 5)).isZero();
        assertThat(RankingMetrics.firstRelevantRank(List.of(1L, 2L), Set.of(), 5)).isZero();
    }

    @Test
    @DisplayName("k <= 0 或参数为空时一律返回 0，不抛异常")
    void degenerateInputsAreSafe() {
        assertThat(RankingMetrics.hitCount(List.of(1L), Set.of(1L), 0)).isZero();
        assertThat(RankingMetrics.recall(null, Set.of(1L), 5)).isZero();
        assertThat(RankingMetrics.recall(List.of(1L), null, 5)).isZero();
        assertThat(RankingMetrics.reciprocalRank(-1)).isZero();
    }
}
