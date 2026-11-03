package com.knowledgehub.document.chunk.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.knowledgehub.document.chunk.entity.DocumentChunk;
import com.knowledgehub.document.chunk.mapper.DocumentChunkMapper;
import com.knowledgehub.document.chunk.service.ChunkService;
import com.knowledgehub.document.parsing.ChunkingProperties;
import com.knowledgehub.document.parsing.ContentHash;
import com.knowledgehub.document.parsing.TextChunk;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * chunk 落库实现。
 *
 * 为什么 @Transactional 加在 replaceChunks 上而不是 handler 上：
 *   handler 里除了落 chunk，还有"读对象存储 + 抽取 + 切分"这些网络 IO / CPU 密集
 *   操作。如果 handler 整体包事务，整个处理期间都会占住数据库连接（Hikari 池只有
 *   10 个），并发处理几份文档就把连接池打空。事务只包"软删 + 插入"这段纯写库，
 *   是最小事务边界，与第 4 周"上传不加事务"是同一个原则：事务里不能有网络 IO。
 */
@Service
public class ChunkServiceImpl implements ChunkService {

    private final DocumentChunkMapper chunkMapper;

    private final ChunkingProperties properties;

    public ChunkServiceImpl(DocumentChunkMapper chunkMapper, ChunkingProperties properties) {
        this.chunkMapper = chunkMapper;
        this.properties = properties;
    }

    @Override
    @Transactional
    public void replaceChunks(Long documentId, Long kbId, List<TextChunk> chunks) {
        LocalDateTime now = nowUtc();

        // 先软删旧的：重解析是"全量替换"，不是"增量追加"。
        // 删旧 + 插新在同一事务里，插入失败回滚时旧 chunk 也会还原。
        chunkMapper.softDeleteByDocumentId(documentId, now);

        if (chunks == null || chunks.isEmpty()) {
            return;
        }

        List<DocumentChunk> entities = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            TextChunk source = chunks.get(i);
            DocumentChunk entity = new DocumentChunk();
            entity.setDocumentId(documentId);
            entity.setKbId(kbId);
            entity.setChunkIndex(i);
            entity.setContent(source.content());
            entity.setContentHash(ContentHash.sha256Hex(source.content()));
            entity.setChunkingVersion(properties.getVersion());
            entity.setPageStart(source.pageStart());
            entity.setPageEnd(source.pageEnd());
            entities.add(entity);
        }

        chunkMapper.batchInsert(entities);
    }

    /**
     * 读某文档的存活 chunk，按 chunk_index 升序。
     *
     * 为什么不加 @Transactional(readOnly = true)：
     *   单条 SELECT，不需要事务；加 readOnly 只会多一次事务拦截的开销。
     *   而它被索引流程调用时本身就在一个无事务的长流程里（含 embedding 网络调用），
     *   在这里开事务反而会把连接握到索引结束——正好是我们要避免的。
     *
     * 为什么用 MP 的 LambdaQueryWrapper 而不是手写 XML：
     *   @TableLogic 对 MP 自动生成的 SQL 生效，会自动带上 deleted = 0，
     *   不用像我手写 XML 那样再记一次。这条查询没有 JOIN、没有复杂条件，
     *   用 Wrapper 比 XML 更不容易漏条件。
     */
    @Override
    public List<DocumentChunk> listByDocumentId(Long documentId) {
        if (documentId == null) {
            return List.of();
        }
        return chunkMapper.selectList(
                Wrappers.<DocumentChunk>lambdaQuery()
                        .eq(DocumentChunk::getDocumentId, documentId)
                        .orderByAsc(DocumentChunk::getChunkIndex)
                        .orderByAsc(DocumentChunk::getId));
    }

    /**
     * 删除文档时的 chunk 清理（第 8 周）。
     *
     * 为什么用软删而不是物理 DELETE：
     *   document_chunks 从第 6 周起就带 deleted 列，重解析也是软删——
     *   保持一致才能让"这些 chunk 曾经存在过"这件事可追溯（排查索引残留、
     *   对比新旧切分结果时用得上）。物理删除会丢掉这次比对能力。
     *   代价是表会持续增长，由第 11 周压测后按需加归档（不在本期范围）。
     */
    @Override
    public int deleteByDocument(Long documentId) {
        if (documentId == null) {
            return 0;
        }
        return chunkMapper.softDeleteByDocumentId(documentId, nowUtc());
    }

    /**
     * 手写 SQL 不经过 AuditFieldHandler，updated_at 必须在这里显式指定 UTC，
     * 否则会用 JVM 默认时区，与库里其它 UTC 时间混在一列。
     */
    private static LocalDateTime nowUtc() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }
}
