package com.knowledgehub.document.task.service.impl;

import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.enums.DocumentStatus;
import com.knowledgehub.document.mapper.DocumentMapper;
import com.knowledgehub.document.service.DocumentStateService;
import com.knowledgehub.document.task.config.TaskProperties;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.entity.DocumentTask;
import com.knowledgehub.document.task.enums.DocumentTaskStatus;
import com.knowledgehub.document.task.mapper.DocumentTaskMapper;
import com.knowledgehub.document.task.service.DocumentTaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * 入队实现。
 *
 * 为什么两个入队方法都带 @Transactional 且事务里只有数据库操作：
 *   入队要保证"任务写进去了、文档状态也推进了"两者要么都成、要么都不成，
 *   否则会出现"文档已 QUEUED 但任务没写"（文档永远没人处理）或
 *   "任务写了但文档还停在 UPLOADED"（消费者领取时推进状态会失败）的中间态。
 *   事务里没有网络 IO（投递消息在事务外、由调用方负责），符合第 4 周定下的
 *   "事务边界贴着数据库操作画"这条准则。
 *
 * 幂等键为什么用 UUID：
 *   每次入队（无论上传还是重试）都是独立的一次任务，需要一个全局唯一的标识
 *   贯穿"入队 → 消息 → 消费"链路，且唯一索引作为防重复的最后一道闸。
 *   UUID 去连字符后 32 位，落在 VARCHAR(64) 内。
 */
@Service
public class DocumentTaskServiceImpl implements DocumentTaskService {

    private static final Logger log = LoggerFactory.getLogger(DocumentTaskServiceImpl.class);

    private final DocumentMapper documentMapper;
    private final DocumentTaskMapper taskMapper;
    private final DocumentStateService documentStateService;
    private final TaskProperties properties;

    public DocumentTaskServiceImpl(
            DocumentMapper documentMapper,
            DocumentTaskMapper taskMapper,
            DocumentStateService documentStateService,
            TaskProperties properties) {
        this.documentMapper = documentMapper;
        this.taskMapper = taskMapper;
        this.documentStateService = documentStateService;
        this.properties = properties;
    }

    @Override
    @Transactional
    public TaskMessage enqueueNewDocument(Document document) {
        // 状态由服务端固定：先落 UPLOADED，再由状态机真实走一遍 UPLOADED→QUEUED
        document.setStatus(DocumentStatus.UPLOADED.name());
        if (document.getDocVersion() == null) {
            document.setDocVersion(1);
        }
        documentMapper.insert(document);

        TaskMessage message = enqueue(document.getId());
        // enqueue 已把数据库里的状态推进到 QUEUED，这里同步回入参对象，
        // 否则调用方（upload）返回给客户端的 status 还停在 UPLOADED，与库不一致。
        document.setStatus(DocumentStatus.QUEUED.name());
        return message;
    }

    @Override
    @Transactional
    public TaskMessage enqueueRetry(Long docId) {
        return enqueue(docId);
    }

    /**
     * 写任务行 + 推进文档状态到 QUEUED。两个入口共用，保证"入队"只有一种做法。
     */
    private TaskMessage enqueue(Long docId) {
        DocumentTask task = new DocumentTask();
        task.setDocumentId(docId);
        task.setIdempotencyKey(newIdempotencyKey());
        task.setStatus(DocumentTaskStatus.PENDING.name());
        task.setAttemptCount(0);
        task.setMaxAttempts(properties.getMaxAttempts());
        taskMapper.insert(task);

        // 状态机推进：UPLOADED→QUEUED 或 FAILED→QUEUED。这里不关心来源状态，
        // 只声明"目标 QUEUED"，是否合法由 DocumentStateService 校验。
        documentStateService.transition(docId, DocumentStatus.QUEUED);

        log.info("document task enqueued: taskId={}, documentId={}, idempotencyKey={}",
                task.getId(), docId, task.getIdempotencyKey());
        return new TaskMessage(task.getId(), docId, task.getIdempotencyKey());
    }

    private static String newIdempotencyKey() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
