package com.knowledgehub.document.task.processor;

import com.knowledgehub.document.task.dto.DocumentTaskContext;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.enums.TaskType;
import com.knowledgehub.document.task.handler.ParsingDocumentTaskHandler;
import com.knowledgehub.support.IntegrationTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 调度核心逻辑的集成测试：领取、幂等、重试退避、死信、文档删除竞争。
 *
 * 与真实消费者不同，这里不经过 RabbitMQ，直接调 DocumentTaskProcessor.process()。
 * 数据库是 Testcontainers 起的真实 MySQL（不是 H2）——本类断言的核心是
 * "claim 的 CAS 影响行数""终态判断"，这两件事依赖数据库的真实语义。
 *
 * 处理器为什么用 @MockitoBean 而不是自建桩 bean：
 *   第 8 周起处理器是按 TaskType 分发的 bean 集合，额外注册一个桩 bean 会让
 *   "PARSE 有两个处理器"，谁执行取决于 bean 注册顺序。@MockitoBean 是直接替换掉
 *   ParsingDocumentTaskHandler 这个 bean 本身，集合里依然只有一个 PARSE 处理器，
 *   行为完全确定。
 */
@SpringBootTest
@Transactional
class DocumentTaskProcessorTest extends IntegrationTestSupport {

    @Autowired
    private DocumentTaskProcessor processor;

    @MockitoBean
    private ParsingDocumentTaskHandler handler;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void stubHandler() {
        // 默认让模拟的处理器"声称支持 PARSE"，否则分发会以"没有处理器"失败。
        // 每个用例自己决定它是否抛异常。
        when(handler.supports(any())).thenReturn(true);
    }

    @Test
    void successMarksTaskSucceededAndDocumentProcessing() {
        long docId = seedDocument("QUEUED");
        long taskId = seedTask(docId, "PENDING", 0);

        MessageDisposition result = processor.process(new TaskMessage(taskId, docId, "key-1"));

        assertSame(MessageDisposition.ACK, result);
        assertEquals("SUCCEEDED", taskStatus(taskId));
        assertEquals("PROCESSING", documentStatus(docId));

        ArgumentCaptor<DocumentTaskContext> captor = ArgumentCaptor.forClass(DocumentTaskContext.class);
        verify(handler, times(1)).handle(captor.capture());
        // 上下文必须带上任务类型与版本号：处理器写索引时要用版本号做过期判断
        assertEquals(TaskType.PARSE, captor.getValue().type());
        assertEquals(1, captor.getValue().docVersion());
    }

    @Test
    void terminalTaskIsSkipped() {
        long docId = seedDocument("QUEUED");
        long taskId = seedTask(docId, "SUCCEEDED", 1);

        MessageDisposition result = processor.process(new TaskMessage(taskId, docId, "key"));

        assertSame(MessageDisposition.ACK, result);
        assertEquals("SUCCEEDED", taskStatus(taskId));
        verify(handler, never()).handle(any());
    }

    @Test
    void processingTaskIsSkippedAsDuplicateDelivery() {
        long docId = seedDocument("QUEUED");
        long taskId = seedTask(docId, "PROCESSING", 1);

        MessageDisposition result = processor.process(new TaskMessage(taskId, docId, "key"));

        assertSame(MessageDisposition.ACK, result);
        assertEquals("PROCESSING", taskStatus(taskId));
        verify(handler, never()).handle(any());
    }

    @Test
    void failureSchedulesRetryWithBackoff() {
        long docId = seedDocument("QUEUED");
        long taskId = seedTask(docId, "PENDING", 0);
        doThrow(new RuntimeException("boom")).when(handler).handle(any());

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
        doThrow(new RuntimeException("permanent")).when(handler).handle(any());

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
        verify(handler, never()).handle(any());
    }

    /**
     * 第 8 周新增：CLEANUP 任务不推进文档状态。
     *
     * 这是本周最容易踩的坑：如果沿用第 5 周"无条件推进 PROCESSING"的写法，
     * 清理任务会在第一步就撞上 DELETING → PROCESSING 的非法迁移，
     * 任务被放弃、文档永久停在 DELETING。
     */
    @Test
    void cleanupTaskDoesNotTouchDocumentStatus() {
        long docId = seedDocument("DELETING");
        long taskId = seedTask(docId, "PENDING", 0, TaskType.CLEANUP.name());

        // 清理处理器是真实 bean（清理逻辑由它自己的测试覆盖），
        // 这里只关心"调度框架没有动文档状态"。
        // 文档没有 fileKey、也没有 chunk，清理会正常走完并落 DELETED。
        MessageDisposition result = processor.process(new TaskMessage(taskId, docId, "key"));

        assertSame(MessageDisposition.ACK, result);
        assertEquals("SUCCEEDED", taskStatus(taskId));
        // 清理成功后文档落终态并被软删除，selectById 查不到 → 用原始 SQL 读
        assertEquals("DELETED", documentStatus(docId));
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
        return seedTask(docId, status, attemptCount, TaskType.PARSE.name());
    }

    private long seedTask(long docId, String status, int attemptCount, String taskType) {
        // task_type 与 doc_version 是 V7 新增列，这里显式写入以复现真实任务行
        jdbcTemplate.update(
                "INSERT INTO document_tasks "
                        + "(document_id, idempotency_key, task_type, doc_version, status, attempt_count, max_attempts) "
                        + "VALUES (?, ?, ?, 1, ?, ?, 3)",
                docId, "idem-" + System.nanoTime(), taskType, status, attemptCount);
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
