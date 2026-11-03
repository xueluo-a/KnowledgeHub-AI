package com.knowledgehub.document.reindex.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.enums.DocumentStatus;
import com.knowledgehub.document.mapper.DocumentMapper;
import com.knowledgehub.document.reindex.ReindexService;
import com.knowledgehub.document.reindex.dto.ReindexResult;
import com.knowledgehub.document.task.dto.TaskMessage;
import com.knowledgehub.document.task.mq.TaskMessagePublisher;
import com.knowledgehub.document.task.service.DocumentTaskService;
import com.knowledgehub.knowledge.acl.KbAccessGuard;
import com.knowledgehub.knowledge.acl.KbRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 重建索引实现。
 *
 * 为什么每篇文档独立入队、独立投递，而不是攒一批再发：
 *   入队是数据库事务（写任务行 + 推进状态 + 版本号 +1），投递是网络 IO。
 *   一批文档放进同一个事务，锁持有时间与批量大小成正比，期间同库的上传请求全被阻塞。
 *   逐篇处理最坏情况是"跑了一半失败"，这时已经受理的文档会正常处理完，
 *   用户再点一次重建即可（重复重建是幂等的：版本号继续 +1，旧任务被判过期）。
 *
 * 为什么投递失败不中断整批：
 *   投递失败的文档，任务行已经写进表里且状态是 PENDING，第 5 周的孤儿扫描器
 *   会在阈值时间后把它重新投递。中断整批只会让后面本该成功的文档也停下来，
 *   收益为零、代价是用户要重新点一次。
 */
@Service
public class ReindexServiceImpl implements ReindexService {

    private static final Logger log = LoggerFactory.getLogger(ReindexServiceImpl.class);

    /**
     * 允许重建的来源状态。
     *
     * 为什么把 FAILED 也算进来：
     *   失败的文档通常是因为当时的嵌入服务不可用、切分参数不对这类"外部原因"，
     *   修好之后用户期望能直接重建，而不是"先删再重传"——重传会换掉文档 id，
     *   第 9 周已经产生的历史引用会全部指空。
     *
     * 为什么不包含 QUEUED / PROCESSING / INDEXING：
     *   它们正在被处理，再入队一条任务只会让两条任务竞争同一份 chunk；
     *   而且每入队一次版本号 +1，会把正在跑的那条任务作废，等于"点一下重建，
     *   正在处理的进度全部白费"。让用户等它跑完再点，是更可预期的行为。
     */
    private static final List<String> REINDEXABLE_STATUSES =
            List.of(DocumentStatus.READY.name(), DocumentStatus.FAILED.name());

    private final DocumentMapper documentMapper;

    private final KbAccessGuard kbAccessGuard;

    private final DocumentTaskService documentTaskService;

    private final TaskMessagePublisher taskMessagePublisher;

    public ReindexServiceImpl(
            DocumentMapper documentMapper,
            KbAccessGuard kbAccessGuard,
            DocumentTaskService documentTaskService,
            TaskMessagePublisher taskMessagePublisher) {
        this.documentMapper = documentMapper;
        this.kbAccessGuard = kbAccessGuard;
        this.documentTaskService = documentTaskService;
        this.taskMessagePublisher = taskMessagePublisher;
    }

    @Override
    public ReindexResult reindexDocument(Long userId, Long docId) {
        Document document = documentMapper.selectById(docId);
        if (document == null) {
            // 越权与不存在返回同一个 404：不让调用方通过状态码探测"某个 id 是否存在"
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND, "document not found: docId=" + docId);
        }
        kbAccessGuard.requireRole(document.getKbId(), userId, KbRole.EDITOR);

        if (!REINDEXABLE_STATUSES.contains(document.getStatus())) {
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "document is not reindexable in current status: docId=" + docId
                            + ", status=" + document.getStatus());
        }

        enqueueAndPublish(docId);
        return new ReindexResult(1, 0);
    }

    @Override
    public ReindexResult reindexKnowledgeBase(Long userId, Long kbId) {
        kbAccessGuard.requireRole(kbId, userId, KbRole.OWNER);

        // 只把"可重建"的文档查出来：状态过滤写在 SQL 里而不是查全表再筛，
        // 是因为一个库可能有上千篇文档，把已删除 / 处理中的都拉回应用层再过滤
        // 只是白白多传几千行。
        List<Document> candidates = documentMapper.selectList(
                Wrappers.<Document>lambdaQuery()
                        .eq(Document::getKbId, kbId)
                        .in(Document::getStatus, REINDEXABLE_STATUSES));

        long aliveTotal = documentMapper.selectCount(
                Wrappers.<Document>lambdaQuery().eq(Document::getKbId, kbId));

        int accepted = 0;
        int skipped = 0;
        for (Document document : candidates) {
            try {
                enqueueAndPublish(document.getId());
                accepted++;
            } catch (BusinessException e) {
                // 查询与入队之间文档状态可能变了（别的 worker 刚把它推进到 PROCESSING）。
                // 这不是错误，记一笔跳过继续下一个。
                skipped++;
                log.info("reindex skipped: docId={}, reason={}", document.getId(), e.getMessage());
            }
        }

        // 总数减去候选，就是"因为状态不满足从一开始就没被选中"的数量
        skipped += (int) (aliveTotal - candidates.size());
        log.info("kb reindex accepted: kbId={}, accepted={}, skipped={}, aliveTotal={}",
                kbId, accepted, skipped, aliveTotal);
        return new ReindexResult(accepted, skipped);
    }

    /**
     * 入队 + 投递。投递失败只记日志，交给孤儿扫描器兜底——
     * 与 DocumentServiceImpl.publishSafely 同一条策略，理由见那里的注释。
     */
    private void enqueueAndPublish(Long docId) {
        TaskMessage message = documentTaskService.enqueueReindex(docId);
        try {
            taskMessagePublisher.publish(message);
        } catch (RuntimeException e) {
            log.warn("reindex message publish failed, orphan scanner will requeue: taskId={}, docId={}",
                    message.taskId(), docId, e);
        }
    }
}
