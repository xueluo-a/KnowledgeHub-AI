package com.knowledgehub.document.task.service.impl;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.enums.DocumentStatus;
import com.knowledgehub.document.mapper.DocumentMapper;
import com.knowledgehub.document.service.DocumentStateService;
import com.knowledgehub.document.task.config.TaskProperties;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.entity.DocumentTask;
import com.knowledgehub.document.task.enums.DocumentTaskStatus;
import com.knowledgehub.document.task.enums.TaskType;
import com.knowledgehub.document.task.mapper.DocumentTaskMapper;
import com.knowledgehub.document.task.service.DocumentTaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * 入队实现。
 *
 * 为什么所有入队方法都带 @Transactional 且事务里只有数据库操作：
 *   入队要保证"任务写进去了、文档状态也推进了"两者要么都成、要么都不成，
 *   否则会出现"文档已 QUEUED 但任务没写"（文档永远没人处理）或
 *   "任务写了但文档还停在 UPLOADED"（消费者领取时推进状态会失败）的中间态。
 *   事务里没有网络 IO（投递消息在事务外、由调用方负责），符合第 4 周定下的
 *   "事务边界贴着数据库操作画"这条准则。
 *
 * 第 8 周的版本号自增为什么也在事务里：
 *   "doc_version +1" 与"写任务行（携带这个新版本号）"必须同时成立。
 *   如果分两个事务，中间失败就会得到"版本号跳了一格但没有对应任务"的结果——
 *   下一次重建的版本号与索引里实际内容之间出现空洞，排查时无法解释。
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
            // 首次上传就是第 1 版。不在这里自增：自增的语义是"覆盖已有内容"，
            // 新文档没有可覆盖的旧版本。
            document.setDocVersion(1);
        }
        documentMapper.insert(document);

        TaskMessage message = insertTask(document.getId(), TaskType.PARSE, document.getDocVersion());
        documentStateService.transition(document.getId(), DocumentStatus.QUEUED);

        // 同步回入参对象，否则调用方（upload）返回给客户端的 status 还停在 UPLOADED，与库不一致
        document.setStatus(DocumentStatus.QUEUED.name());
        return message;
    }

    @Override
    @Transactional
    public TaskMessage enqueueRetry(Long docId) {
        Document document = requireDocument(docId);
        // 重试不升版本：内容没变，只是同一次索引又失败了一次。
        // 升版本会让"重试"与"重建"在索引侧表现一致，反而掩盖了两者的区别。
        TaskMessage message = insertTask(docId, TaskType.PARSE, document.getDocVersion());
        documentStateService.transition(docId, DocumentStatus.QUEUED);
        return message;
    }

    @Override
    @Transactional
    public TaskMessage enqueueReindex(Long docId) {
        // 先自增再读：自增在 SQL 里做，行锁保证并发的两次重建拿到不同版本号。
        documentMapper.bumpDocVersion(docId, nowUtc());
        Document document = requireDocument(docId);

        TaskMessage message = insertTask(docId, TaskType.PARSE, document.getDocVersion());
        // READY → QUEUED 或 FAILED → QUEUED。目标状态写死在这里，
        // 客户端只能表达"我要重建"，不能指定落到哪个状态（第 3 周定下的约定）。
        documentStateService.transition(docId, DocumentStatus.QUEUED);

        log.info("document reindex enqueued: docId={}, docVersion={}", docId, document.getDocVersion());
        return message;
    }

    @Override
    @Transactional
    public TaskMessage enqueueCleanup(Long docId) {
        Document document = requireDocument(docId);
        // 清理任务不推进文档状态：调用方已经把它推到 DELETING 了。
        // 版本号照旧写进去（表上是 NOT NULL），但清理链路不读它——
        // 清理是按 documentId 全删，与版本无关。
        return insertTask(docId, TaskType.CLEANUP, document.getDocVersion());
    }

    /**
     * 写任务行。四个入口共用，保证"写任务"只有一种做法。
     *
     * 不在这里推进文档状态：四个调用方的目标状态不一致（QUEUED / 不推进），
     * 混在一起只会让人误以为入队一定会改文档状态。
     */
    private TaskMessage insertTask(Long docId, TaskType type, Integer docVersion) {
        DocumentTask task = new DocumentTask();
        task.setDocumentId(docId);
        task.setIdempotencyKey(newIdempotencyKey());
        task.setTaskType(type.name());
        task.setDocVersion(docVersion == null ? 1 : docVersion);
        task.setStatus(DocumentTaskStatus.PENDING.name());
        task.setAttemptCount(0);
        task.setMaxAttempts(properties.getMaxAttempts());
        taskMapper.insert(task);

        log.info("document task enqueued: taskId={}, documentId={}, type={}, docVersion={}, idempotencyKey={}",
                task.getId(), docId, type, task.getDocVersion(), task.getIdempotencyKey());
        return new TaskMessage(task.getId(), docId, task.getIdempotencyKey());
    }

    private Document requireDocument(Long docId) {
        Document document = documentMapper.selectById(docId);
        if (document == null) {
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND, "document not found: docId=" + docId);
        }
        return document;
    }

    private static String newIdempotencyKey() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static LocalDateTime nowUtc() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }
}
