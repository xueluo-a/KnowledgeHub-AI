package com.knowledgehub.document.chunk.service;

import com.knowledgehub.document.chunk.entity.DocumentChunk;
import com.knowledgehub.document.parsing.TextChunk;

import java.util.List;

/**
 * chunk 落库的服务边界。
 *
 * 为什么把"落 chunk"收进 Service 而不是让 handler 直接操作 Mapper：
 *   落库涉及"软删旧 + 批量插新 + 补齐 content_hash/chunking_version/chunk_index"
 *   这些规则，如果散在 handler 里，第 8 周做 reindex（也要重建 chunk）时就得
 *   复制一遍这套逻辑。收进 Service 后，handler 和 reindex 共用同一个入口。
 */
public interface ChunkService {

    /**
     * 替换某文档的全部 chunk：先软删旧的，再批量插入新的。
     *
     * 整个方法在一个事务里：软删和插入要么都成功、要么都回滚，
     * 文档不会处于"旧 chunk 被删、新 chunk 没写进去"的半成品状态。
     *
     * @param documentId 所属文档
     * @param kbId       所属知识库（冗余写入 chunk，加速按库过滤）
     * @param chunks     切分结果，顺序即原文顺序
     */
    void replaceChunks(Long documentId, Long kbId, List<TextChunk> chunks);

    /**
     * 按原文顺序读取某文档当前存活的全部 chunk（第 7 周建索引用）。
     *
     * 为什么返回实体而不是某种"索引视图"：
     *   索引层需要 id / chunkIndex / content / pageStart / pageEnd / contentHash /
     *   chunkingVersion，几乎就是整行。再造一个投影对象，只是把同样的字段抄一遍，
     *   每加一列要改两处。实体在这里是"数据载体"，不构成对表结构的额外暴露
     *   （调用方拿到实体也改不了库，因为它是只读场景）。
     *
     * 排序为什么必须在 SQL 里做：chunk_index 决定上下文顺序。
     *   第 9 周拼上下文时，同一文档的 chunk 必须按原文顺序排列，
     *   否则模型读到的是跳跃的句子，答案会莫名其妙。
     *
     * @return 按 chunk_index 升序的 chunk 列表，文档没有 chunk 时返回空列表
     */
    List<DocumentChunk> listByDocumentId(Long documentId);

    /**
     * 软删某文档的全部 chunk（第 8 周删除清理用）。
     *
     * 为什么删除清理要单独一个方法，而不是复用 replaceChunks(docId, kbId, List.of())：
     *   replaceChunks 的语义是"用一批新内容替换旧内容"，它要求调用方提供 kbId，
     *   而且将来若加上"chunk 数量为 0 时不删"之类的优化，删除路径会被静默影响。
     *   删除是独立意图，值得一个名字明确、语义单一的方法。
     *
     * 返回受影响行数，供清理任务记录"删了多少条"——排查"索引清了但库里的 chunk 还在"
     * 这类问题时，日志里有这个数字能立刻区分"没删"和"删了 0 行（本来就没有）"。
     */
    int deleteByDocument(Long documentId);
}
