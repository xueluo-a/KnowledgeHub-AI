package com.knowledgehub.document.task.processor;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.document.enums.DocumentStatus;
import com.knowledgehub.document.parsing.DocumentParseException;
import com.knowledgehub.document.service.DocumentStateService;
import com.knowledgehub.document.task.config.TaskProperties;
import com.knowledgehub.document.task.dto.DocumentTaskContext;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.entity.DocumentTask;
import com.knowledgehub.document.task.enums.DocumentTaskStatus;
import com.knowledgehub.document.task.enums.TaskType;
import com.knowledgehub.document.task.handler.DocumentTaskHandler;
import com.knowledgehub.document.task.mapper.DocumentTaskMapper;
import com.knowledgehub.document.task.retry.RetryPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 任务消费的核心调度逻辑：领取 → 推进文档 → 调处理器 → 成功/重试/死信。
 *
 * 为什么独立成一个类，而不是把逻辑写进 @RabbitListener 方法：
 *   @RabbitListener 方法依赖 Channel、deliveryTag 这些 RabbitMQ 类型，测试时必须
 *   跑一个真实 broker。把调度逻辑抽出来后，DocumentTaskConsumer 只剩"收消息 →
 *   调 processor → 按结果 ack/reject"的薄壳，而 processor 可以在集成测试里
 *   直接调用、直接断言，不碰 RabbitMQ。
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
    private final Map<TaskType, DocumentTaskHandler> handlers;
    private final RetryPolicy retryPolicy;
    private final TaskProperties properties;

    public DocumentTaskProcessor(
            DocumentTaskMapper taskMapper,
            DocumentStateService documentStateService,
            List<DocumentTaskHandler> handlers,
            RetryPolicy retryPolicy,
            TaskProperties properties) {
        this.taskMapper = taskMapper;
        this.documentStateService = documentStateService;
        this.handlers = indexByType(handlers);
        this.retryPolicy = retryPolicy;
        this.properties = properties;
    }

    /**
     * 构造期就把"类型 → 处理器"的映射建好，而不是每次处理时线性查找。
     *
     * 为什么在这里做重复检测并直接抛异常：
     *   两个处理器都声称支持 PARSE 时，"到底谁执行"取决于 bean 的注册顺序——
     *   那是一个没人能预测的行为，而且改了别的配置就可能变。
     *   让应用启动失败，比让某个类型的任务被错误的处理器悄悄处理要好。
     */
    private static Map<TaskType, DocumentTaskHandler> indexByType(List<DocumentTaskHandler> handlers) {
        Map<TaskType, DocumentTaskHandler> map = new EnumMap<>(TaskType.class);
        for (DocumentTaskHandler handler : handlers) {
            for (TaskType type : TaskType.values()) {
                if (!handler.supports(type)) {
                    continue;
                }
                DocumentTaskHandler previous = map.put(type, handler);
                if (previous != null) {
                    throw new IllegalStateException("duplicate DocumentTaskHandler for task type " + type
                            + ": " + previous.getClass().getName() + " and " + handler.getClass().getName());
                }
            }
        }
        return map;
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

        TaskType type = TaskType.parse(task.getTaskType());
        DocumentTaskHandler handler = handlerFor(type);

        // 只有 PARSE 任务需要把文档推进到 PROCESSING。
        // CLEANUP 任务执行时文档处于 DELETING（删除接口已经推进过），
        // 它不需要也不允许再改文档状态——DELETING 只能到 DELETED，
        // 而那一刻由清理处理器在真正清完数据之后触发（见 CleanupDocumentTaskHandler）。
        //
        // 第 8 周之前这里无条件推进 PROCESSING，加了 CLEANUP 之后如果不区分类型，
        // 清理任务会在第一步就抛"非法迁移"并被放弃，文档永久停在 DELETING。
        if (type == TaskType.PARSE) {
            try {
                documentStateService.transitionIfNotAlready(
                        message.documentId(), DocumentStatus.PROCESSING, null, null);
            } catch (BusinessException e) {
                log.warn("document not processable, abandon task: taskId={}, documentId={}, reason={}",
                        taskId, message.documentId(), e.getMessage());
                taskMapper.fail(taskId, truncate(e.getMessage()), nowUtc());
                return MessageDisposition.ACK;
            }
        }

        try {
            handler.handle(new DocumentTaskContext(
                    taskId, message.documentId(), type, task.getDocVersion()));
            taskMapper.succeed(taskId, nowUtc());
            log.info("task succeeded: taskId={}, documentId={}, type={}",
                    taskId, message.documentId(), type);
            return MessageDisposition.ACK;
        } catch (Exception e) {
            return onFailure(message, task, e);
        }
    }

    /**
     * 按任务类型取处理器。
     *
     * 找不到就抛异常而不是"什么都不做然后算成功"：
     * 那只可能是代码错误（新增了 TaskType 但没写实现类），
     * 静默成功会让这类任务永远堆积且看不出问题。构造期已经建好映射，
     * 走到这里的"找不到"只可能是运行期新增了枚举值却没重新装配。
     */
    private DocumentTaskHandler handlerFor(TaskType type) {
        DocumentTaskHandler handler = handlers.get(type);
        if (handler == null) {
            throw new IllegalStateException(
                    "no DocumentTaskHandler registered for task type: " + type);
        }
        return handler;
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
                // 解析失败要带出具体 error_code（如 EMPTY_TEXT 让前端提示"扫描件"），
                // 其余失败沿用 TASK_FAILED。error_code 写进 documents.error_code，前端可按它分支。
                String errorCode = e instanceof DocumentParseException dpe
                        ? dpe.getErrorCode() : "TASK_FAILED";
                documentStateService.transitionIfNotAlready(
                        message.documentId(), DocumentStatus.FAILED, errorCode, reason);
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
