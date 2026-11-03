package com.knowledgehub.retrieval.index;

/**
 * 一条待写入索引的 chunk（业务侧 → 存储侧的传输形态）。
 *
 * 为什么不直接把 DocumentChunk 实体传给索引层：
 *   1) 实体带 deleted / created_at / updated_at 这些与检索无关的列，
 *      传过去等于告诉存储层"这些字段你也可以用"，而它们不该出现在索引里；
 *   2) 索引文档需要 documentName（来自 documents 表）和 embeddingModel（来自当前配置），
 *      这两个字段不属于 document_chunks 表。用专门的传输对象，谁提供什么一目了然。
 *
 * 为什么 embeddingModel 要写进每个文档而不是只记在索引 settings 里：
 *   索引 settings 只能记录"当前期望值"，无法阻止历史数据里混着旧模型的向量
 *   （比如换模型后只重建了一半文档）。写在文档上是"数据自带出处"，
 *   检索时能精确判断本次查询向量能否与该文档比较。
 */
public record IndexedChunk(
        long chunkId,
        long documentId,
        long kbId,
        /**
         * 本次写入对应的文档版本号（第 8 周新增）。
         *
         * 它是"这份索引内容属于文档的第几次处理"的标签，写入时同时用作 ES 的外部版本号，
         * 让"旧版本晚到"这件事在存储层也能被拒绝，而不只依赖应用层的判断。
         * 应用层判断解决的是"整个任务过期"（连同向量计算一起省掉），
         * ES 版本号解决的是"两个任务交错落地"——两者覆盖的窗口不同，都需要。
         */
        int documentVersion,
        String documentName,
        int chunkIndex,
        String content,
        Integer pageStart,
        Integer pageEnd,
        String contentHash,
        String chunkingVersion,
        String embeddingModel) {
}
