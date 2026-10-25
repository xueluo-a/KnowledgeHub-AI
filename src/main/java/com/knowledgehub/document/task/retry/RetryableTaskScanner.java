package com.knowledgehub.document.task.retry;

import com.knowledgehub.document.task.config.TaskProperties;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.entity.DocumentTask;
import com.knowledgehub.document.task.mapper.DocumentTaskMapper;
import com.knowledgehub.document.task.mq.TaskMessagePublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 重试扫描器：把"该被重新触发"的任务重新投递。
 *
 * 为什么需要扫描器，而不是在失败时直接 sleep 后重发：
 *   sleep 会占住消费者线程（线程池很小），且消费者重启后这些"在等重试"的任务
 *   就再也没人管。把"下次重试时间"持久化到 available_at，交给一个独立的定时任务
 *   统一触发，消费者线程只做短促的"取消息 → 处理 → 立即返回"，永不阻塞。
 *
 * 两个职责：
 *   ① requeueRetryable：RETRY_WAIT 且 available_at 到期的任务，改回 PENDING 重新投递。
 *      这是指数退避重试的"定时闹钟"。
 *   ② requeueOrphans：PENDING 但长时间未被消费的孤儿任务重新投递。
 *      这是对"发布失败 / 消息丢失"的兜底——入队时任务已写库，但发布消息那一步
 *      可能失败，没有这个兜底，任务会永远卡在 PENDING 无人问津。
 *
 * 为什么扫描器也要靠 CAS（markPending）而不是直接改状态后投递：
 *   多个应用实例各自跑扫描器时，会同时扫到同一条到期任务。markPending 用
 *   status = 'RETRY_WAIT' 做条件，保证只有一个实例能把它改回 PENDING 并投递，
 *   其余实例的 UPDATE 影响行数为 0，直接跳过——避免重复投递导致重复处理。
 */
@Component
public class RetryableTaskScanner {

    private static final Logger log = LoggerFactory.getLogger(RetryableTaskScanner.class);

    /** 单次扫描最多处理的任务数，防止积压时一次捞出全部任务造成消息洪峰。 */
    private static final int BATCH_SIZE = 100;

    private final DocumentTaskMapper taskMapper;
    private final TaskMessagePublisher publisher;
    private final TaskProperties properties;

    public RetryableTaskScanner(
            DocumentTaskMapper taskMapper,
            TaskMessagePublisher publisher,
            TaskProperties properties) {
        this.taskMapper = taskMapper;
        this.publisher = publisher;
        this.properties = properties;
    }

    /**
     * 定时扫描入口。fixedDelayString 引用配置里的 Duration，
     * Spring 支持 ISO-8601 格式（如 PT30S），与 TaskProperties 的声明保持一致。
     */
    @Scheduled(fixedDelayString = "${knowledgehub.task.retry-scan-interval}")
    public void scan() {
        requeueRetryable();
        requeueOrphans();
    }

    void requeueRetryable() {
        LocalDateTime now = nowUtc();
        List<DocumentTask> due = taskMapper.selectRetryable(now, BATCH_SIZE);
        for (DocumentTask task : due) {
            int affected = taskMapper.markPending(task.getId(), now);
            if (affected == 1) {
                publisher.publish(toMessage(task));
                log.info("retry task requeued: taskId={}, attempt={}",
                        task.getId(), task.getAttemptCount());
            }
        }
    }

    void requeueOrphans() {
        LocalDateTime before = nowUtc().minus(properties.getOrphanRescanAfter());
        List<DocumentTask> orphans = taskMapper.selectOrphanPending(before, BATCH_SIZE);
        for (DocumentTask task : orphans) {
            publisher.publish(toMessage(task));
            log.info("orphan task requeued: taskId={}, documentId={}",
                    task.getId(), task.getDocumentId());
        }
    }

    private static TaskMessage toMessage(DocumentTask task) {
        return new TaskMessage(
                task.getId(), task.getDocumentId(), task.getIdempotencyKey());
    }

    private static LocalDateTime nowUtc() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }
}
