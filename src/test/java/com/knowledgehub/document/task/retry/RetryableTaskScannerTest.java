package com.knowledgehub.document.task.retry;

import com.knowledgehub.document.task.support.InMemoryTaskMessagePublisher;
import com.knowledgehub.document.task.support.TestTaskConfig;
import com.knowledgehub.support.FixedEmbeddingConfig;
import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 重试扫描器的集成测试：到期任务重新投递、孤儿任务兜底投递。
 */
@SpringBootTest
@Transactional
@Import({TestTaskConfig.class, FixedEmbeddingConfig.class})
class RetryableTaskScannerTest extends IntegrationTestSupport {

    @Autowired
    private RetryableTaskScanner scanner;

    @Autowired
    private InMemoryTaskMessagePublisher publisher;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void reset() {
        publisher.clear();
    }

    @Test
    void requeueRetryableMovesDueTaskToPendingAndPublishes() {
        long docId = seedDocument("PROCESSING");
        long taskId = seedTask(docId, "RETRY_WAIT", nowUtc().minusMinutes(1));

        scanner.requeueRetryable();

        assertEquals("PENDING", taskStatus(taskId));
        assertNull(taskAvailableAt(taskId));
        assertEquals(1, publisher.size());
        assertEquals(taskId, publisher.published().get(0).taskId());
    }

    @Test
    void requeueRetryableSkipsTaskNotYetDue() {
        long docId = seedDocument("PROCESSING");
        long taskId = seedTask(docId, "RETRY_WAIT", nowUtc().plusMinutes(5));

        scanner.requeueRetryable();

        // 还没到重试时间，必须保持 RETRY_WAIT，也不投递
        assertEquals("RETRY_WAIT", taskStatus(taskId));
        assertEquals(0, publisher.size());
    }

    @Test
    void requeueOrphansPublishesStalePendingTask() {
        long docId = seedDocument("QUEUED");
        // PENDING 但 updated_at 已经是很久之前（超过 orphan-rescan-after 阈值）
        long taskId = seedTask(docId, "PENDING", null);
        jdbcTemplate.update(
                "UPDATE document_tasks SET updated_at = ? WHERE id = ?",
                nowUtc().minusHours(1), taskId);

        scanner.requeueOrphans();

        // 孤儿任务状态不变（仍 PENDING），只是重新投递消息触发处理
        assertEquals("PENDING", taskStatus(taskId));
        assertEquals(1, publisher.size());
        assertEquals(taskId, publisher.published().get(0).taskId());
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

    private long seedTask(long docId, String status, LocalDateTime availableAt) {
        jdbcTemplate.update(
                "INSERT INTO document_tasks (document_id, idempotency_key, status, attempt_count, "
                        + "max_attempts, available_at) VALUES (?, ?, ?, 1, 3, ?)",
                docId, "idem-" + System.nanoTime(), status, availableAt);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM document_tasks", Long.class);
    }

    private String taskStatus(long taskId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM document_tasks WHERE id = ?", String.class, taskId);
    }

    private LocalDateTime taskAvailableAt(long taskId) {
        return jdbcTemplate.queryForObject(
                "SELECT available_at FROM document_tasks WHERE id = ?", LocalDateTime.class, taskId);
    }

    private static LocalDateTime nowUtc() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }
}
