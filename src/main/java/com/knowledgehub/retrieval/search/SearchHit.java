package com.knowledgehub.retrieval.search;

/**
 * 一条召回的 chunk（融合前后都用它）。
 *
 * 为什么是 record 而不是实体：它不映射任何表，是 ES 查询结果的投影。
 * 用 record 让"不可变"成为编译期事实——融合过程会不断生成新的结果列表，
 * 如果这些对象可变，某处顺手改了 score 就会让"两路原始分数"和"融合分数"混在一起。
 *
 * 为什么带上 documentName 而不是只留 documentId 让上层再查库：
 *   第 9 周组上下文时要给模型"来源哪篇文档"，如果要按 documentId 回查 MySQL，
 *   10 条结果就是 10 次往返（或一次 IN 查询 + 内存拼装）。名称在索引时就已冗余进 ES，
 *   一次查询全部带出。代价是文档改名后索引里的名称会短暂过期——由第 8 周的
 *   reindex 与"改名触发重建"兜底，可以接受。
 *
 * @param chunkId      document_chunks.id，第 9 周校验引用是否属于召回集合就靠它
 * @param documentId   所属文档
 * @param kbId         所属知识库（权限过滤的粒度）
 * @param documentName 文档名称（冗余，见上）
 * @param chunkIndex   在文档内的序号，从 0 开始，用于按原文顺序排列上下文
 * @param content      chunk 原文
 * @param pageStart    起始页（仅 PDF，从 1 开始）
 * @param pageEnd      结束页（含）
 * @param score        分数。单路模式是原始分（BM25 分或余弦相似度），HYBRID 是 RRF 分。
 *                     两种分的量纲完全不同，不能跨模式比较大小。
 */
public record SearchHit(
        long chunkId,
        long documentId,
        long kbId,
        String documentName,
        int chunkIndex,
        String content,
        Integer pageStart,
        Integer pageEnd,
        double score) {

    /**
     * 替换分数，其余字段不变（RRF 融合时用）。
     */
    public SearchHit withScore(double newScore) {
        return new SearchHit(
                chunkId, documentId, kbId, documentName,
                chunkIndex, content, pageStart, pageEnd, newScore);
    }
}
