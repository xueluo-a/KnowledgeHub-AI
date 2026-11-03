package com.knowledgehub.retrieval.search;

import java.util.List;

/**
 * 一次检索的完整结果。
 *
 * 为什么把"两路各召回多少条"也带出来（keywordCandidateCount / vectorCandidateCount）：
 *   混合检索最常见的问题不是"结果不好"，而是"某一路根本没召回到东西"——
 *   比如 IK 分词器没装，BM25 路恒为 0 条，融合后退化成纯向量，但外表看一切正常。
 *   把两路候选数暴露出来，第 7 节的验收清单里可以直接断言"两路都非空"。
 *   这两个数字只对调试有意义，第 9 周组装 RAG 时可以忽略。
 *
 * @param mode                  实际使用的模式
 * @param hits                  最终结果（已按相关度降序、已截断到 topK）
 * @param keywordCandidateCount 关键词一路在融合前的候选条数（单路 VECTOR 模式恒为 0）
 * @param vectorCandidateCount  向量一路在融合前的候选条数（单路 KEYWORD 模式恒为 0）
 * @param elapsedMs             本次检索在服务端的总耗时（毫秒）
 */
public record SearchResult(
        SearchMode mode,
        List<SearchHit> hits,
        int keywordCandidateCount,
        int vectorCandidateCount,
        long elapsedMs) {

    public SearchResult {
        hits = List.copyOf(hits);
    }

    /** 空结果（无权访问任何知识库时用，不发出任何查询）。 */
    public static SearchResult empty(SearchMode mode) {
        return new SearchResult(mode, List.of(), 0, 0, 0L);
    }
}
