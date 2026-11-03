package com.knowledgehub.retrieval.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reciprocal Rank Fusion（RRF）：把两路有序结果合并成一个有序结果。
 *
 * 公式：score(d) = Σ_i 1 / (k + rank_i(d))
 *   rank 从 1 开始（不是 0，否则 k 的语义会被平移一位）；
 *   d 未出现在第 i 路时，该项不参与求和（不是记 0 分以外的惩罚）；
 *   k 取 60（{@link com.knowledgehub.retrieval.config.RetrievalProperties.Search#getRrfK()} 可配）。
 *
 * 为什么用 RRF 而不是"分数加权求和"（如 0.3 * bm25 + 0.7 * cosine）：
 *   BM25 分数是无界的（随语料与查询词数变化，可能 3 也可能 30），
 *   余弦相似度恒在 [-1, 1]。两者直接加权，权重实际上被量纲差异吞掉了——
 *   同一个 0.3/0.7 在不同语料上表现完全不同，必须每次重新调权重。
 *   RRF 只用名次，天然免疫量纲问题：换语料、换模型、换分词器都不用重调。
 *   业界（Elastic、Weaviate、Vespa）的混合检索默认实现都是 RRF，跟着用有据可循。
 *
 * 代价（要能说清楚，面试会问）：RRF 丢掉了分数里"差多远"的信息——
 *   第 1 名比第 2 名强 10 倍还是强 1%，融合后一视同仁。
 *   如果某一路的分数分布本身很有信息量（比如向量相似度 0.9 vs 0.3 是"命中"与"沾边"的区别），
 *   RRF 会把这个区别抹掉。要保留就得做分数归一化（min-max 或 z-score）再加权，
 *   而归一化需要知道两路的分数量纲，等于把"免疫量纲"的优点还回去。
 *   本周选 RRF：稳定、无需调参，第 10 周评测若发现不足再换。
 */
public final class RrfFusion {

    private RrfFusion() {
    }

    /**
     * 融合两路结果。
     *
     * @param keywordHits 一路结果，按相关度降序（调用方保证有序）
     * @param vectorHits  另一路结果，按相关度降序
     * @param k           RRF 常数，建议 60
     * @param topK        融合后返回条数上限
     * @return 按 RRF 分降序的新列表；分相同时按 chunkId 升序，保证结果稳定可复现
     */
    public static List<SearchHit> fuse(
            List<SearchHit> keywordHits,
            List<SearchHit> vectorHits,
            int k,
            int topK) {

        if (k <= 0) {
            throw new IllegalArgumentException("rrf k must be positive: " + k);
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be positive: " + topK);
        }

        // LinkedHashMap：保持"首次出现"的顺序，便于调试时看出哪路先命中。
        // 最终排序不依赖插入顺序，所以这里用 LinkedHashMap 只是为了可读性。
        Map<Long, Accumulator> merged = new LinkedHashMap<>();

        accumulate(merged, keywordHits, k);
        accumulate(merged, vectorHits, k);

        List<SearchHit> fused = new ArrayList<>(merged.size());
        for (Accumulator acc : merged.values()) {
            fused.add(acc.hit.withScore(acc.score));
        }

        fused.sort(Comparator
                .comparingDouble(SearchHit::score).reversed()
                .thenComparingLong(SearchHit::chunkId));

        return fused.size() <= topK ? fused : new ArrayList<>(fused.subList(0, topK));
    }

    /**
     * 单路融合（只排序、不加分），供 KEYWORD / VECTOR 两种单路模式复用，
     * 让"三种模式的输出形状完全一致"，上层不需要按模式分支处理。
     */
    public static List<SearchHit> single(List<SearchHit> hits, int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be positive: " + topK);
        }
        if (hits.size() <= topK) {
            return new ArrayList<>(hits);
        }
        return new ArrayList<>(hits.subList(0, topK));
    }

    private static void accumulate(Map<Long, Accumulator> merged, List<SearchHit> hits, int k) {
        int rank = 0;
        for (SearchHit hit : hits) {
            rank++;
            double contribution = 1.0 / (k + rank);
            Accumulator acc = merged.get(hit.chunkId());
            if (acc == null) {
                // 元数据以首次出现的这一路为准；两路来自同一个索引文档，元数据理应一致
                merged.put(hit.chunkId(), new Accumulator(hit, contribution));
            } else {
                acc.score += contribution;
            }
        }
    }

    /** 累加器：hit 保留元数据，score 是可变的累加值。 */
    private static final class Accumulator {

        private final SearchHit hit;

        private double score;

        private Accumulator(SearchHit hit, double score) {
            this.hit = hit;
            this.score = score;
        }
    }
}
