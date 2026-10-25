package com.knowledgehub.document.task.processor;

import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.support.StubDocumentTaskHandler;
import com.knowledgehub.document.task.support.TestTaskConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * 调度核心逻辑的集成测试：领取、幂等、重试退避、死信、文档删除竞争。
 *
 * 与真实消费者不同，这里不经过 RabbitMQ，直接调 DocumentTaskProcessor.process()，
 * 用 H2 库 + 可编程的 StubDocumentTaskHandler 验证每一条调度路径。
 *
 * @Transactional 让每个方法结束自动回滚，测试之间互不影响；
 * 数据用 JdbcTemplate 直接播种，绕开 Service/权限，精确控制任务与文档的初始状态。
 */
@SpringBootTest
@Transactional
@Import(TestTaskConfig.class)
class DocumentTaskProcessorTest {

    @Autowired
    private DocumentTaskProcessor processor;

    @Autowired
    private StubDocumentTaskHandler handler;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void reset() {
        handler.clear();
    }

    @Test
    void successMarksTaskSucceededAndDocumentProcessing() {
        long docId = seedDocument("QUEUED");
        long taskId = seedTask(docId, "PENDING", 0);
        String key = "key-1";

        MessageDisposition result = processor.process(new TaskMessage(taskId, docId, key));

        assertSame(MessageDisposition.ACK, result);
        assertEquals("SUCCEEDED", taskStatus(taskId));
        assertEquals("PROCESSING", documentStatus(docId));
        assertEquals(1, handler.handledCount());
    }

    @Test
    void terminalTaskIsSkipped() {
        long docId = seedDocument("QUEUED");
        long taskId = seedTask(docId, "SUCCEEDED", 1);

        MessageDisposition result = processor.process(new TaskMessage(taskId, docId, "key"));

        assertSame(MessageDisposition.ACK, result);
        assertEquals("SUCCEEDED", taskStatus(taskId));
        // 已到终态，处理器不应被再次调用
        assertEquals(0, handler.handledCount());
    }

    @Test
    void processingTaskIsSkippedAsDuplicateDelivery() {
        long docId = seedDocument("QUEUED");
        long taskId = seedTask(docId, "PROCESSING", 1);

        MessageDisposition result = processor.process(new TaskMessage(taskId, docId, "key"));

        assertSame(MessageDisposition.ACK, result);
        assertEquals("PROCESSING", taskStatus(taskId));
        assertEquals(0, handler.handledCount());
    }

    @Test
    void failureSchedulesRetryWithBackoff() {
        long docId = seedDocument("QUEUED");
        long taskId = seedTask(docId, "PENDING", 0);
        handler.failWith(new RuntimeException("boom"));

        MessageDisposition result = processor.process(new TaskMessage(taskId, docId, "key"));

        assertSame(MessageDisposition.ACK, result);
        Map<String, Object> row = taskRow(taskId);
        assertEquals("RETRY_WAIT", row.get("status"));
        // claim 时 attempt_count 已 +1
        assertEquals(1, ((Number) row.get("attempt_count")).intValue());
        assertNotNull(row.get("available_at"));
        assertEquals("boom", row.get("last_error"));
        // 文档已推进到 PROCESSING，重试期间保持
        assertEquals("PROCESSING", documentStatus(docId));
    }

    @Test
    void exceededAttemptsDeadLettersAndFailsDocument() {
        // attempt_count=2，claim 后变 3，达到 max=3 → 死信
        long docId = seedDocument("QUEUED");
        long taskId = seedTask(docId, "PENDING", 2);
        handler.failWith(new RuntimeException("permanent"));

        MessageDisposition result = processor.process(new TaskMessage(taskId, docId, "key"));

        assertSame(MessageDisposition.REJECT, result);
        assertEquals("FAILED", taskStatus(taskId));
        assertEquals("FAILED", documentStatus(docId));
    }

    @Test
    void deletedDocumentAbandonsTask() {
        long docId = seedDocument("QUEUED");
        long taskId = seedTask(docId, "PENDING", 0);
        // 软删除文档：deleted = id，@TableLogic 会令 selectById 查不到它
        jdbcTemplate.update("UPDATE documents SET deleted = id, status = 'DELETED' WHERE id = ?", docId);

        MessageDisposition result = processor.process(new TaskMessage(taskId, docId, "key"));

        // 文档没了，任务放弃但不进死信（重试无用），正常确认
        assertSame(MessageDisposition.ACK, result);
        assertEquals("FAILED", taskStatus(taskId));
        assertEquals(0, handler.handledCount());
    }

    // ------------------------------------------------------------------
    // 播种辅助
    // ------------------------------------------------------------------

    private long seedDocument(String status) {
        String username = "u-" + System.nanoTime();
        jdbcTemplate.update(
                "INSERT INTO users (username, email, password_hash, display_name, status) "
                        + "VALUES (?, ?, 'hash', 'U', 1)", username, username + "@example.com");
        jdbcTemplate.update(
                "INSERT INTO knowledge_bases (owner_id, name, deleted) "
                        + "SELECT id, 'kb', 0 FROM users WHERE username = ?", username);
        long kbId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM knowledge_bases", Long.class);
        jdbcTemplate.update(
                "INSERT INTO documents (kb_id, name, doc_type, status, doc_version, deleted) "
                        + "VALUES (?, 'test.pdf', 'pdf', ?, 1, 0)",
                kbId, status);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM documents", Long.class);
    }

    private long seedTask(long docId, String status, int attemptCount) {
        jdbcTemplate.update(
                "INSERT INTO document_tasks (document_id, idempotency_key, status, attempt_count, max_attempts) "
                        + "VALUES (?, ?, ?, ?, 3)",
                docId, "idem-" + System.nanoTime(), status, attemptCount);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM document_tasks", Long.class);
    }

    private String taskStatus(long taskId) {
        return (String) taskRow(taskId).get("status");
    }

    private Map<String, Object> taskRow(long taskId) {
        return jdbcTemplate.queryForMap(
                "SELECT status, attempt_count, available_at, last_error FROM document_tasks WHERE id = ?",
                taskId);
    }

    private String documentStatus(long docId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM documents WHERE id = ?", String.class, docId);
    }
}
