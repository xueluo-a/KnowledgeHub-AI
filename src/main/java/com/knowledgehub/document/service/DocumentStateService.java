package com.knowledgehub.document.service;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.enums.DocumentStatus;
import com.knowledgehub.document.mapper.DocumentMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 文档状态迁移的唯一入口。
 *
 * 为什么单独抽一个 Service，而不是把改状态的代码写在 DocumentServiceImpl 里：
 *   "状态只由服务端推进"这句话要落地，就必须有一个地方能回答"谁可以改 status"。
 *   把这个能力收进本类之后，全项目只有这一处会写 documents.status，
 *   审查时 grep 一下 compareAndSetStatus 就能确认没有第二条路径。
 *   第 5 周 MQ 消费者、第 6 周解析器、第 7 周索引器都通过本类改状态，
 *   而不是各自 update 自己的字段——状态机因此不会被某个新模块绕过。
 *
 * 为什么"读当前状态 + 校验 + 条件更新"要循环重试：
 *   这三步不是原子的。读到时是 PROCESSING，写上时可能已经变成 FAILED。
 *   重试的语义是"重读一次最新状态，再判断这次迁移是否还合法"，
 *   而不是"强行再写一次"——所以每轮都要重新过状态机校验。
 *
 * 为什么本周重试 3 次且不 sleep：
 *   本周没有并发写状态的来源（上传是同步的），冲突几乎只可能来自用户重复点击。
 *   第 5 周引入多 worker 后需要改成带退避的重试，那时再引入延迟，
 *   现在加 sleep 只会拖慢接口且掩盖不了任何真实问题。
 */
@Service
public class DocumentStateService {

    private static final Logger log = LoggerFactory.getLogger(DocumentStateService.class);

    /** CAS 冲突后的最大尝试次数：3 次足够覆盖"偶发撞车"，又不至于让一个坏请求长时间占线程。 */
    private static final int MAX_ATTEMPTS = 3;

    private final DocumentMapper documentMapper;

    public DocumentStateService(DocumentMapper documentMapper) {
        this.documentMapper = documentMapper;
    }

    /**
     * 推进到目标状态（无失败信息）。
     */
    public Document transition(Long docId, DocumentStatus target) {
        return transition(docId, target, null, null);
    }

    /**
     * 推进到目标状态，并写入失败原因（仅 FAILED 需要）。
     *
     * @return 迁移后的文档（status 已是 target，未重新查库）
     * @throws BusinessException RESOURCE_NOT_FOUND(404) 文档不存在或已删除；
     *                           CONFLICT(409) 当前状态不允许该迁移，或多次 CAS 冲突
     */
    public Document transition(
            Long docId,
            DocumentStatus target,
            String errorCode,
            String errorMessage) {

        if (docId == null || target == null) {
            throw new BusinessException(
                    ErrorCode.VALIDATION_ERROR, "docId and target status must not be null");
        }

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            // selectById 带 @TableLogic，已软删除的文档查不到 → 按"不存在"处理
            Document document = documentMapper.selectById(docId);
            if (document == null) {
                throw new BusinessException(
                        ErrorCode.RESOURCE_NOT_FOUND, "document not found: docId=" + docId);
            }

            DocumentStatus current = DocumentStatus.parse(document.getStatus());
            if (!current.canTransitTo(target)) {
                // 非法迁移是"请求与当前资源状态冲突"，语义上是 409 而不是 400：
                // 参数本身没错，是资源当前状态不允许这件事。
                throw new BusinessException(
                        ErrorCode.CONFLICT,
                        "illegal document status transition: docId=" + docId
                                + ", from=" + current + ", to=" + target);
            }

            int affected = documentMapper.compareAndSetStatus(
                    docId, current.name(), target.name(), errorCode, errorMessage, nowUtc());

            if (affected == 1) {
                log.info("document status changed: docId={}, {} -> {}", docId, current, target);
                document.setStatus(target.name());
                document.setErrorCode(errorCode);
                document.setErrorMessage(errorMessage);
                return document;
            }

            log.warn("document status CAS conflict, retrying: docId={}, attempt={}, expected={}",
                    docId, attempt, current);
        }

        throw new BusinessException(
                ErrorCode.CONFLICT,
                "document status was modified concurrently, please retry: docId=" + docId);
    }

    /**
     * 幂等推进：若文档已经是目标状态则直接返回，否则走一次正常的 CAS 迁移。
     *
     * 为什么需要一个与 transition 不同的"幂等"变体：
     *   transition 在"当前状态 == 目标状态"时会被状态机拒绝（X→X 不在迁移表里），
     *   抛 409。这在"用户主动提交重复请求"时是正确行为；
     *   但 MQ 消费者是 at-least-once 投递，同一条消息可能被消费两次，
     *   第二次消费时文档可能已经被第一次消费推进到了 PROCESSING。
     *   此时"已经是目标状态"不是错误，而是"这件事已经做过了"，应该静默通过，
     *   否则重复投递会制造一堆无意义的 409 告警，甚至把任务误标 FAILED。
     *
     * 为什么只是"已经是目标状态就跳过"，而不是"任意状态都吞掉"：
     *   如果当前是 FAILED 而目标是 PROCESSING，那依然是非法的、必须报错，
     *   否则会掩盖真实的状态错乱。幂等的范围只到"重复执行同一迁移"，不扩大到
     *   "跳过一切校验"。
     */
    public Document transitionIfNotAlready(
            Long docId,
            DocumentStatus target,
            String errorCode,
            String errorMessage) {

        Document document = documentMapper.selectById(docId);
        if (document == null) {
            throw new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND, "document not found: docId=" + docId);
        }

        if (target.name().equals(document.getStatus())) {
            return document;
        }
        return transition(docId, target, errorCode, errorMessage);
    }

    /**
     * 删除的第一步：把文档推到 DELETING。
     *
     * 第 3~7 周这里一步走完 DELETING → DELETED（当时没有清理链路，两步在同一事务里
     * 连续执行，外部看不到中间态）。第 8 周起中间插入了真实的清理工作——
     * 删 chunk 行、删 ES 文档、删对象存储原件——这些是网络 IO、会失败、需要重试，
     * 不能塞进用户请求线程。所以拆成两个方法：
     *   本方法只做"对外宣布我要删了"（短、纯数据库）；
     *   收尾由 {@link #finishDelete(Long)} 在清理任务成功之后执行。
     *
     * 为什么必须先把状态落成 DELETING 再入队：
     *   否则"删除请求已受理"和"文档还能被检索到"会同时成立，
     *   用户删了文件却搜得到内容，这是最直接的越权感知。
     *   落成 DELETING 之后，检索侧虽然还能查到旧的 ES 文档，
     *   但文档列表已经不再显示它，且清理任务正在推进——这是一个可解释的中间态。
     */
    public void markDeleting(Long docId) {
        transition(docId, DocumentStatus.DELETING);
    }

    /**
     * 删除的第二步：DELETING → DELETED，并写入逻辑删除标记。
     *
     * 调用方只有清理任务处理器（CleanupDocumentTaskHandler）：它已经在 ES 与
     * 对象存储上做完了清理，才允许把文档落到终态。
     *
     * 为什么这条 SQL 里带着 "status = DELETING" 的条件：
     *   它保证了"只有已经在删除中的文档才能到终态"。清理任务重复执行（MQ 至少一次投递）
     *   时，第二次会更新 0 行——这是幂等的正确表现，不是错误，所以返回 false 而不是抛异常。
     *
     * @return true 表示本次真正完成了收尾；false 表示已经被收尾过（幂等重复执行）
     */
    public boolean finishDelete(Long docId) {
        int affected = documentMapper.finishDelete(
                docId, DocumentStatus.DELETING.name(), DocumentStatus.DELETED.name(), nowUtc());

        if (affected == 0) {
            log.info("document already finalized as deleted, skip: docId={}", docId);
            return false;
        }
        log.info("document deleted: docId={}", docId);
        return true;
    }

    /**
     * 写库统一用 UTC。
     * 手写 SQL 不经过 AuditFieldHandler，时区必须在这里显式指定，
     * 否则会用 JVM 默认时区（东八区），与库里其它 UTC 时间混在一列。
     */
    private static LocalDateTime nowUtc() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }
}
