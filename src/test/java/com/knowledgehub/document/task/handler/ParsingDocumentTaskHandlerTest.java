package com.knowledgehub.document.task.handler;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.knowledgehub.document.chunk.entity.DocumentChunk;
import com.knowledgehub.document.chunk.mapper.DocumentChunkMapper;
import com.knowledgehub.document.parsing.DocumentParseException;
import com.knowledgehub.document.support.StorageTestSupport;
import com.knowledgehub.document.task.dto.DocumentTaskContext;
import com.knowledgehub.document.task.enums.TaskType;
import com.knowledgehub.support.FixedEmbeddingConfig;
import com.knowledgehub.support.IntegrationTestSupport;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ParsingDocumentTaskHandler 的端到端集成测试：真实解析 + 落 chunk + 推进状态。
 *
 * 与第 5 周的 DocumentTaskProcessorTest 不同，这里注入的是真实 ParsingDocumentTaskHandler
 * （而非 Mockito 桩），用真实的 MinIO 容器塞入文档内容，验证"取原件 → 抽取 → 切分 → 落库"
 * 整条解析链路。
 */
@SpringBootTest
@Transactional
@Import(FixedEmbeddingConfig.class)
class ParsingDocumentTaskHandlerTest extends IntegrationTestSupport {

    @Autowired
    private ParsingDocumentTaskHandler handler;

    @Autowired
    private StorageTestSupport storage;

    @Autowired
    private DocumentChunkMapper chunkMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void parsesTxtAndAdvancesToReady() {
        long docId = seedDocument("txt", "note.txt");
        String fileKey = "kb/1/" + uuid32() + ".txt";
        jdbcTemplate.update("UPDATE documents SET file_key = ? WHERE id = ?", fileKey, docId);
        storage.putBytes(fileKey, "# 标题\n\n正文内容。\n\n第二段内容。".getBytes(StandardCharsets.UTF_8), "text/plain");

        handler.handle(parseContext(docId));

        // 解析 + 索引都完成，文档 PROCESSING → INDEXING → READY
        assertEquals("READY", documentStatus(docId));
        // chunk 已落库
        List<DocumentChunk> chunks = chunkMapper.selectList(
                new LambdaQueryWrapper<DocumentChunk>()
                        .eq(DocumentChunk::getDocumentId, docId));
        assertFalse(chunks.isEmpty(), "解析后应落 chunk");
        assertTrue(chunks.get(0).getContent().contains("标题"));
    }

    @Test
    void parsesMarkdownAndRecordsHeading() {
        long docId = seedDocument("md", "guide.md");
        String fileKey = "kb/1/" + uuid32() + ".md";
        jdbcTemplate.update("UPDATE documents SET file_key = ? WHERE id = ?", fileKey, docId);
        storage.putBytes(fileKey, "# 部署指南\n\n第一步。\n\n# 常见问题\n\n第二步。".getBytes(StandardCharsets.UTF_8), "text/markdown");

        handler.handle(parseContext(docId));

        assertEquals("READY", documentStatus(docId));
        List<DocumentChunk> chunks = chunkMapper.selectList(
                new LambdaQueryWrapper<DocumentChunk>()
                        .eq(DocumentChunk::getDocumentId, docId)
                        .orderByAsc(DocumentChunk::getChunkIndex));
        // 两个标题把文档切成至少两个 chunk
        assertTrue(chunks.size() >= 2, "两个 Markdown 标题应切出至少两个 chunk");
    }

    @Test
    void emptyPdfThrowsEmptyText() throws IOException {
        long docId = seedDocument("pdf", "scanned.pdf");
        String fileKey = "kb/1/" + uuid32() + ".pdf";
        jdbcTemplate.update("UPDATE documents SET file_key = ? WHERE id = ?", fileKey, docId);
        // 空 PDF（无文本层，模拟扫描件）：抽取结果为空
        storage.putBytes(fileKey, createEmptyPdf(), "application/pdf");

        DocumentParseException ex = assertThrows(DocumentParseException.class,
                () -> handler.handle(parseContext(docId)));

        assertEquals(DocumentParseException.EMPTY_TEXT, ex.getErrorCode(),
                "扫描件（空文本）应标记为 EMPTY_TEXT 而非笼统的解析失败");
    }

    @Test
    void documentWithoutFileKeyThrowsParseException() {
        long docId = seedDocument("txt", "nofile.txt");
        // 不设置 file_key（保持 NULL）

        DocumentParseException ex = assertThrows(DocumentParseException.class,
                () -> handler.handle(parseContext(docId)));

        assertEquals(DocumentParseException.PARSE_FAILED, ex.getErrorCode());
    }

    private long seedDocument(String docType, String name) {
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
                        + "VALUES (?, ?, ?, 'PROCESSING', 1, 0)", kbId, name, docType);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM documents", Long.class);
    }

    /**
     * 构造 PARSE 任务的上下文。版本号固定为 1：种子文档的 doc_version 就是 1，
     * 版本号只影响"是否过期"的判断，不影响解析本身。
     */
    private DocumentTaskContext parseContext(long docId) {
        return new DocumentTaskContext(99L, docId, TaskType.PARSE, 1);
    }

    private String documentStatus(long docId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM documents WHERE id = ?", String.class, docId);
    }

    private String uuid32() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private byte[] createEmptyPdf() throws IOException {
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
