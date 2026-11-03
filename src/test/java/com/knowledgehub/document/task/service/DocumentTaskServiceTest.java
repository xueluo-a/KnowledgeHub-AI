package com.knowledgehub.document.task.service;

import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.entity.DocumentTask;
import com.knowledgehub.document.task.mapper.DocumentTaskMapper;
import com.knowledgehub.document.task.support.TestTaskConfig;
import com.knowledgehub.support.FixedEmbeddingConfig;
import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 入队事务的集成测试：document + task 同事务、状态推进、幂等键生成。
 */
@SpringBootTest
@Transactional
@Import({TestTaskConfig.class, FixedEmbeddingConfig.class})
class DocumentTaskServiceTest extends IntegrationTestSupport {

    @Autowired
    private DocumentTaskService documentTaskService;

    @Autowired
    private DocumentTaskMapper taskMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void enqueueNewDocumentCreatesDocumentTaskAndQueues() {
        long kbId = seedKb();

        Document document = new Document();
        document.setKbId(kbId);
        document.setName("需求.pdf");
        document.setDocType("pdf");
        document.setFileKey("kb/" + kbId + "/abc.pdf");
        document.setFileSize(100L);
        document.setContentType("application/pdf");
        document.setSha256("a".repeat(64));

        TaskMessage message = documentTaskService.enqueueNewDocument(document);

        // document 已落库且推进到 QUEUED
        assertEquals("QUEUED", documentStatus(document.getId()));

        // task 已写入、PENDING、默认 max_attempts
        DocumentTask task = taskMapper.selectById(message.taskId());
        assertNotNull(task);
        assertEquals("PENDING", task.getStatus());
        assertEquals(0, task.getAttemptCount());
        assertEquals(3, task.getMaxAttempts());
        assertNotNull(task.getIdempotencyKey());

        // 返回的消息与库一致
        assertEquals(document.getId(), message.documentId());
        assertEquals(task.getIdempotencyKey(), message.idempotencyKey());
    }

    @Test
    void enqueueRetryRequeuesFailedDocument() {
        long kbId = seedKb();
        long docId = seedDocument(kbId, "FAILED");

        TaskMessage message = documentTaskService.enqueueRetry(docId);

        assertEquals("QUEUED", documentStatus(docId));
        DocumentTask task = taskMapper.selectById(message.taskId());
        assertEquals("PENDING", task.getStatus());
        assertEquals(docId, task.getDocumentId());
    }

    @Test
    void idempotencyKeyIsUniquePerEnqueue() {
        long kbId = seedKb();

        Document first = new Document();
        first.setKbId(kbId);
        first.setName("a.pdf");
        first.setDocType("pdf");
        TaskMessage m1 = documentTaskService.enqueueNewDocument(first);

        Document second = new Document();
        second.setKbId(kbId);
        second.setName("b.pdf");
        second.setDocType("pdf");
        TaskMessage m2 = documentTaskService.enqueueNewDocument(second);

        assertNotEquals(m1.idempotencyKey(), m2.idempotencyKey());
    }

    // ------------------------------------------------------------------
    // 播种辅助
    // ------------------------------------------------------------------

    private long seedKb() {
        String username = "u-" + System.nanoTime();
        jdbcTemplate.update(
                "INSERT INTO users (username, email, password_hash, display_name, status) "
                        + "VALUES (?, ?, 'hash', 'U', 1)", username, username + "@example.com");
        jdbcTemplate.update(
                "INSERT INTO knowledge_bases (owner_id, name, deleted) "
                        + "SELECT id, 'kb', 0 FROM users WHERE username = ?", username);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM knowledge_bases", Long.class);
    }

    private long seedDocument(long kbId, String status) {
        jdbcTemplate.update(
                "INSERT INTO documents (kb_id, name, doc_type, status, doc_version, deleted) "
                        + "VALUES (?, 'test.pdf', 'pdf', ?, 1, 0)",
                kbId, status);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM documents", Long.class);
    }

    private String documentStatus(long docId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM documents WHERE id = ?", String.class, docId);
    }
}
