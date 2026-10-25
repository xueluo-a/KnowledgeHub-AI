package com.knowledgehub.document.task.processor;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.document.enums.DocumentStatus;
import com.knowledgehub.document.service.DocumentStateService;
import com.knowledgehub.document.task.config.TaskProperties;
import com.knowledgehub.document.task.dto.DocumentTaskContext;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.entity.DocumentTask;
import com.knowledgehub.document.task.enums.DocumentTaskStatus;
import com.knowledgehub.document.task.handler.DocumentTaskHandler;
import com.knowledgehub.document.task.mapper.DocumentTaskMapper;
import com.knowledgehub.document.task.retry.RetryPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 任务消费的核心调度逻辑：领取 → 推进文档 → 调处理器 → 成功/重试/死信。
 *
 * 为什么独立成一个类，而不是把逻辑写进 @RabbitListener 方法：
 *   @RabbitListener 方法依赖 Channel、deliveryTag 这些 RabbitMQ 类型，测试时必须
 *   跑一个真实 broker。把调度逻辑抽出来后，DocumentTaskConsumer 只剩"收消息 →
 *   调 processor → 按结果 ack/reject"的薄壳，而 processor 可以在 H2 + 内存发布器
 *   的测试里直接调用、直接断言，不碰 RabbitMQ。
 *
 * 这是本项目第 5 周"可测试性设计"的关键一笔：凡是与外部中间件打交道的代码，
 * 都拆成"纯逻辑"与"薄适配壳"两层，测试只针对前者。
 */
@Component
public class DocumentTaskProcessor {

    private static final Logger log = LoggerFactory.getLogger(DocumentTaskProcessor.class);

    /** last_error 列长 512，异常信息先截断再入库，避免超长消息撞列宽。 */
    private static final int MAX_ERROR_LENGTH = 500;

    private final DocumentTaskMapper taskMapper;
    private final DocumentStateService documentStateService;
    private final DocumentTaskHandler handler;
    private final RetryPolicy retryPolicy;
    private final TaskProperties properties;

    public DocumentTaskProcessor(
            DocumentTaskMapper taskMapper,
            DocumentStateService documentStateService,
            DocumentTaskHandler handler,
            RetryPolicy retryPolicy,
            TaskProperties properties) {
        this.taskMapper = taskMapper;
        this.documentStateService = documentStateService;
        this.handler = handler;
        this.retryPolicy = retryPolicy;
        this.properties = properties;
    }

    /**
     * 处理一条任务消息。
     *
     * @return ACK 表示正常确认；REJECT 表示任务最终失败、应进死信队列
     */
    public MessageDisposition process(TaskMessage message) {
        Long taskId = message.taskId();

        DocumentTask task = taskMapper.selectById(taskId);
        if (task == null) {
            // 任务不存在（理论上消息不会指向不存在的任务，但防脏数据）
            log.warn("task not found, skip: taskId={}", taskId);
            return MessageDisposition.ACK;
        }

        DocumentTaskStatus status = DocumentTaskStatus.parse(task.getStatus());
        if (status.isTerminal()) {
            // 幂等：已到终态的任务，重复消息直接跳过
            log.info("task already terminal, skip: taskId={}, status={}", taskId, status);
            return MessageDisposition.ACK;
        }
        if (status == DocumentTaskStatus.PROCESSING) {
            // 重复投递：第一份消息正在处理（或处理到一半进程崩了，任务还停在 PROCESSING）
            log.info("task already processing, skip duplicate delivery: taskId={}", taskId);
            return MessageDisposition.ACK;
        }

        // 领取（CAS）：只从 PENDING 领取。影响行数为 0 说明已被别的消费者领走。
        int claimed = taskMapper.claim(taskId, nowUtc());
        if (claimed == 0) {
            log.info("claim lost, skip: taskId={}", taskId);
            return MessageDisposition.ACK;
        }
        // claim 在 SQL 里做了 attempt_count + 1，这里重新读一次拿到最新值，
        // 供后续判断"是否已达重试上限"使用
        task = taskMapper.selectById(taskId);

        // 推进文档 QUEUED -> PROCESSING。重复消费时文档可能已经是 PROCESSING，
        // 用幂等推进；文档已删除 / 状态不允许时抛异常，任务放弃、不再重试。
        try {
            documentStateService.transitionIfNotAlready(
                    message.documentId(), DocumentStatus.PROCESSING, null, null);
        } catch (BusinessException e) {
            log.warn("document not processable, abandon task: taskId={}, documentId={}, reason={}",
                    taskId, message.documentId(), e.getMessage());
            taskMapper.fail(taskId, truncate(e.getMessage()), nowUtc());
            return MessageDisposition.ACK;
        }

        try {
            handler.handle(new DocumentTaskContext(taskId, message.documentId()));
            taskMapper.succeed(taskId, nowUtc());
            log.info("task succeeded: taskId={}, documentId={}", taskId, message.documentId());
            return MessageDisposition.ACK;
        } catch (Exception e) {
            return onFailure(message, task, e);
        }
    }

    /**
     * 处理失败分支：未达上限走退避重试，已达上限进死信。
     */
    private MessageDisposition onFailure(TaskMessage message, DocumentTask task, Exception e) {
        int attemptCount = task.getAttemptCount() == null ? 1 : task.getAttemptCount();
        int maxAttempts = task.getMaxAttempts() == null ? properties.getMaxAttempts() : task.getMaxAttempts();
        String reason = truncate(e.getMessage());

        if (attemptCount >= maxAttempts) {
            // 达到上限：任务 FAILED、文档 FAILED、消息进死信
            log.error("task exceeded max attempts, dead-lettering: taskId={}, attempt={}/{}",
                    task.getId(), attemptCount, maxAttempts, e);
            taskMapper.fail(task.getId(), reason, nowUtc());
            try {
                documentStateService.transitionIfNotAlready(
                        message.documentId(), DocumentStatus.FAILED, "TASK_FAILED", reason);
            } catch (BusinessException docError) {
                // 文档状态推进失败不阻断死信：任务已经是 FAILED，文档状态由后续重试/人工处理
                log.warn("failed to mark document FAILED: documentId={}, reason={}",
                        message.documentId(), docError.getMessage());
            }
            return MessageDisposition.REJECT;
        }

        LocalDateTime availableAt = retryPolicy.availableAt(attemptCount);
        taskMapper.scheduleRetry(task.getId(), availableAt, reason, nowUtc());
        log.info("task scheduled for retry: taskId={}, attempt={}/{}, availableAt={}",
                task.getId(), attemptCount, maxAttempts, availableAt);
        return MessageDisposition.ACK;
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }

    private static LocalDateTime nowUtc() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }
}
