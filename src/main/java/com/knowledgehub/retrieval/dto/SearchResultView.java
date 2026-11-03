package com.knowledgehub.retrieval.dto;

import com.knowledgehub.retrieval.search.SearchHit;
import com.knowledgehub.retrieval.search.SearchResult;

import java.util.List;

/**
 * 检索结果的对外视图。
 *
 * 为什么不直接返回 SearchResult：领域对象里的字段是给内部用的（score 量纲、
 * 候选数），对外视图可以把"能保证的契约"和"仅供调试"分开写清楚。
 * 更重要的是——一旦直接暴露领域 record，以后想调整内部结构就成了破坏性接口变更。
 *
 * 关于 score：它只在调试时有意义。KEYWORD 模式是 BM25 分（无界），
 * VECTOR 模式是余弦相似度（[-1,1]），HYBRID 是 RRF 分（约 0~0.033）。
 * 三种量纲完全不同，前端**不能**拿它做进度条或阈值判断。第 9 周 RAG 接口不会暴露它。
 *
 * keywordCandidates 为 0 说明 BM25 一路没召回到东西，最常见的原因是 IK 分词插件没装
 * 或者查询词全是停用词；vectorCandidates 为 0 说明索引里还没有该知识库的 chunk。
 * 这两个数字是第 7 节验收清单里"两路都真的跑起来了"的判断依据。
 */
public record SearchResultView(
        String mode,
        List<HitView> hits,
        int keywordCandidates,
        int vectorCandidates,
        long elapsedMs) {

    public static SearchResultView from(SearchResult result) {
        return new SearchResultView(
                result.mode().name(),
                result.hits().stream().map(HitView::from).toList(),
                result.keywordCandidateCount(),
                result.vectorCandidateCount(),
                result.elapsedMs());
    }

    /**
     * 单条召回。
     *
     * 这里带 content 是刻意的：本周的验收要能"肉眼看到召回了什么"，
     * 否则只能看到一串 chunkId，判断不了检索质量。
     * 第 9 周的产品接口不会整段返回 content，而是返回引用片段 + 文档名。
     */
    public record HitView(
            long chunkId,
            long documentId,
            long kbId,
            String documentName,
            int chunkIndex,
            String content,
            Integer pageStart,
            Integer pageEnd,
            double score) {

        public static HitView from(SearchHit hit) {
            return new HitView(
                    hit.chunkId(),
                    hit.documentId(),
                    hit.kbId(),
                    hit.documentName(),
                    hit.chunkIndex(),
                    hit.content(),
                    hit.pageStart(),
                    hit.pageEnd(),
                    hit.score());
        }
    }
}
