package com.knowledgehub.document.parsing;

/**
 * 切分结果里的一个文本块（chunk）。
 *
 * 这是"切分器"与"落库"之间的中继结构：切分器只负责把文本切成若干块并标出页码，
 * 至于 content_hash、chunking_version、chunk_index 这些落库字段，由 ChunkService
 * 在写入 document_chunks 时统一补齐。这样切分器不依赖数据库，可以脱离 Spring
 * 容器做纯单元测试。
 *
 * @param content   切分后的文本内容
 * @param pageStart 起始页码（从 1 开始）；无页码语义时与 pageEnd 一起为 null
 * @param pageEnd   结束页码（含）
 */
public record TextChunk(String content, Integer pageStart, Integer pageEnd) {
}
