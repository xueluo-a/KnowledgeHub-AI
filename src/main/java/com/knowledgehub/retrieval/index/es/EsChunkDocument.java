package com.knowledgehub.retrieval.index.es;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.knowledgehub.retrieval.index.IndexedChunk;

/**
 * ES 索引文档的 JSON 形态（字段名用下划线，与 mapping 一一对应）。
 *
 * 为什么单独建一个类，而不直接把 IndexedChunk 交给 ES 客户端：
 *   IndexedChunk 是 Java 命名（chunkId），ES mapping 是下划线命名（chunk_id）。
 *   把两种命名混在一处，要么改 mapping 迁就 Java（不符合 ES 惯例，Kibana 里查询别扭），
 *   要么在 IndexedChunk 上挂一堆 @JsonProperty（让业务模型依赖序列化框架）。
 *   中间加一层"传输形态"，两边各自干净；代价是多一个类，成本可以接受。
 *
 * 为什么忽略未知字段：mapping 会随周次增加字段（第 8 周加了 document_version），
 * 旧版本的客户端读新索引时不能因为不认识新字段就炸。向前兼容要一开始就有。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EsChunkDocument(
        @JsonProperty("chunk_id") long chunkId,
        @JsonProperty("document_id") long documentId,
        @JsonProperty("kb_id") long kbId,
        @JsonProperty("document_version") int documentVersion,
        @JsonProperty("document_name") String documentName,
        @JsonProperty("chunk_index") int chunkIndex,
        @JsonProperty("content") String content,
        @JsonProperty("page_start") Integer pageStart,
        @JsonProperty("page_end") Integer pageEnd,
        @JsonProperty("content_hash") String contentHash,
        @JsonProperty("chunking_version") String chunkingVersion,
        @JsonProperty("embedding_model") String embeddingModel,
        /**
         * 向量。读取时永远是 null——检索请求里用 source filter 排除了这个字段
         * （一个 1536 维 float 的 JSON 文本约 15KB，10 条结果就是 150KB 的无用传输）。
         * 保留这个字段是为了写入时能一起序列化。
         */
        @JsonProperty("vector") float[] vector) {

    public static EsChunkDocument of(IndexedChunk chunk, float[] vector) {
        return new EsChunkDocument(
                chunk.chunkId(),
                chunk.documentId(),
                chunk.kbId(),
                chunk.documentVersion(),
                chunk.documentName(),
                chunk.chunkIndex(),
                chunk.content(),
                chunk.pageStart(),
                chunk.pageEnd(),
                chunk.contentHash(),
                chunk.chunkingVersion(),
                chunk.embeddingModel(),
                vector);
    }
}
