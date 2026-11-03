package com.knowledgehub.document.chunk.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.knowledgehub.document.chunk.entity.DocumentChunk;
import com.knowledgehub.document.chunk.mapper.DocumentChunkMapper;
import com.knowledgehub.document.parsing.ContentHash;
import com.knowledgehub.document.parsing.TextChunk;
import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ChunkService 的集成测试：验证"软删旧 + 批量插新"的落库规则。
 */
@SpringBootTest
@Transactional
class ChunkServiceTest extends IntegrationTestSupport {

    @Autowired
    private ChunkService chunkService;

    @Autowired
    private DocumentChunkMapper chunkMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void replaceChunksInsertsWithCorrectMetadata() {
        long docId = seedDocument();
        long kbId = kbIdOf(docId);

        chunkService.replaceChunks(docId, kbId, List.of(
                new TextChunk("第一段内容。", 1, 1),
                new TextChunk("第二段内容。", 2, 2)));

        List<DocumentChunk> saved = chunkMapper.selectList(
                new LambdaQueryWrapper<DocumentChunk>()
                        .eq(DocumentChunk::getDocumentId, docId)
                        .orderByAsc(DocumentChunk::getChunkIndex));

        assertEquals(2, saved.size());
        DocumentChunk first = saved.get(0);
        assertEquals(0, first.getChunkIndex(), "chunk_index 从 0 开始");
        assertEquals("第一段内容。", first.getContent());
        assertEquals(ContentHash.sha256Hex("第一段内容。"), first.getContentHash(), "content_hash 应为内容的 SHA-256");
        assertEquals("v1", first.getChunkingVersion(), "chunking_version 来自配置默认值");
        assertEquals(1, first.getPageStart());
        assertEquals(1, first.getPageEnd());
        assertEquals(kbId, first.getKbId(), "kb_id 冗余写入");
    }

    @Test
    void replaceChunksSoftDeletesOldChunks() {
        long docId = seedDocument();
        long kbId = kbIdOf(docId);

        chunkService.replaceChunks(docId, kbId, List.of(
                new TextChunk("旧一。", null, null),
                new TextChunk("旧二。", null, null)));
        // 重解析：替换成 1 个新 chunk
        chunkService.replaceChunks(docId, kbId, List.of(
                new TextChunk("新一。", null, null)));

        // 存活 chunk 只剩新的 1 个（selectList 走 @TableLogic 自动带 deleted=0）
        List<DocumentChunk> alive = chunkMapper.selectList(
                new LambdaQueryWrapper<DocumentChunk>()
                        .eq(DocumentChunk::getDocumentId, docId));
        assertEquals(1, alive.size());
        assertEquals("新一。", alive.get(0).getContent());

        // 旧的 2 个被软删（deleted = 行 id，非 0）
        Integer deletedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM document_chunks WHERE document_id = ? AND deleted <> 0",
                Integer.class, docId);
        assertEquals(2, deletedCount, "旧的 chunk 应被软删而非物理删除");
    }

    @Test
    void replaceWithEmptyChunksLeavesNoAliveChunks() {
        long docId = seedDocument();
        long kbId = kbIdOf(docId);

        chunkService.replaceChunks(docId, kbId, List.of(new TextChunk("内容。", null, null)));
        chunkService.replaceChunks(docId, kbId, List.of());

        List<DocumentChunk> alive = chunkMapper.selectList(
                new LambdaQueryWrapper<DocumentChunk>()
                        .eq(DocumentChunk::getDocumentId, docId));
        assertTrue(alive.isEmpty(), "空 chunk 列表替换后应无存活 chunk");
    }

    private long seedDocument() {
        String username = "u-" + System.nanoTime();
        jdbcTemplate.update(
                "INSERT INTO users (username, email, password_hash, display_name, status) "
                        + "VALUES (?, ?, 'hash', 'U', 1)", username, username + "@example.com");
        jdbcTemplate.update(
                "INSERT INTO knowledge_bases (owner_id, name, deleted) "
                        + "SELECT id, 'kb', 0 FROM users WHERE username = ?", username);
        long kbId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM knowledge_bases", Long.class);
        jdbcTemplate.update(
                "INSERT INTO documents (kb_id, name, doc_type, status, doc_version, deleted) "
                        + "VALUES (?, 'test.pdf', 'pdf', 'PROCESSING', 1, 0)", kbId);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM documents", Long.class);
    }

    private long kbIdOf(long docId) {
        return jdbcTemplate.queryForObject(
                "SELECT kb_id FROM documents WHERE id = ?", Long.class, docId);
    }
}
