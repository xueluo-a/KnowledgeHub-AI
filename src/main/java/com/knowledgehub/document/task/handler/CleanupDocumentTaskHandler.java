package com.knowledgehub.document.task.handler;

import com.knowledgehub.document.chunk.service.ChunkService;
import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.mapper.DocumentMapper;
import com.knowledgehub.document.service.DocumentStateService;
import com.knowledgehub.document.storage.ObjectStorage;
import com.knowledgehub.document.task.dto.DocumentTaskContext;
import com.knowledgehub.document.task.enums.TaskType;
import com.knowledgehub.retrieval.index.ChunkIndexService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 删除收尾：清理索引 → 清理 chunk 行 → 清理原件 → 文档落 DELETED。
 *
 * 为什么把清理做成一条任务，而不是在 DELETE 接口里同步做完：
 *   三个清理动作里有两个是网络 IO（ES、MinIO）。同步做意味着用户点删除的响应时间
 *   取决于 ES 和对象存储的响应；其中任何一个抖动，删除接口就 500，而文档已经
 *   被推到了 DELETING——用户看到"删除失败"，但文档也回不到 READY 了（DELETING 只能到 DELETED）。
 *   做成任务后，DELETE 接口只做一件确定的事（状态迁移 + 入队，毫秒级），
 *   清理失败由第 5 周的重试与死信机制兜底，不需要新造一套。
 *
 * 为什么清理顺序是"索引 → chunk → 原件"：
 *   按"对用户可见性的影响"排。索引没清，用户还能搜到已删除的内容——这是最严重的问题，
 *   必须最先做、也必须在它失败时立刻让任务重试。
 *   chunk 行没了但索引还在（反过来的顺序）就会产生"搜到一条指向不存在 chunk 的结果"，
 *   第 9 周组装上下文时会拿到空正文。
 *   原件最后删：它只影响存储成本，不影响正确性；而且万一前两步失败要重跑，
 *   重新拿原件（第 9 周做引用回显时可能会用到）还有机会。
 *
 * 为什么每一步都容忍"对象本来就不存在"：
 *   清理任务可能被执行两次（MQ 至少一次投递）。第二次执行时索引已经没了、chunk 已经软删，
 *   这些都必须是成功而不是失败——否则一次正常重投会制造一条无意义的死信。
 *   具体到实现：ES 的 delete_by_query 对"删 0 行"返回成功，软删 SQL 同理，
 *   ObjectStorage.delete 的契约本身就是幂等的（见接口注释）。
 */
@Component
public class CleanupDocumentTaskHandler implements DocumentTaskHandler {

    private static final Logger log = LoggerFactory.getLogger(CleanupDocumentTaskHandler.class);

    private final DocumentMapper documentMapper;

    private final ChunkService chunkService;

    private final ChunkIndexService chunkIndexService;

    private final ObjectStorage objectStorage;

    private final DocumentStateService documentStateService;

    public CleanupDocumentTaskHandler(
            DocumentMapper documentMapper,
            ChunkService chunkService,
            ChunkIndexService chunkIndexService,
            ObjectStorage objectStorage,
            DocumentStateService documentStateService) {
        this.documentMapper = documentMapper;
        this.chunkService = chunkService;
        this.chunkIndexService = chunkIndexService;
        this.objectStorage = objectStorage;
        this.documentStateService = documentStateService;
    }

    @Override
    public boolean supports(TaskType type) {
        return type == TaskType.CLEANUP;
    }

    @Override
    public void handle(DocumentTaskContext context) {
        Long documentId = context.documentId();

        // 用 selectById 而不是 getForIndexing：文档此时还是 DELETING（未软删），
        // @TableLogic 不会挡住它。拿到 fileKey 才能删原件。
        // 如果查不到（已经被收尾过），说明这是重复投递的清理任务，直接返回。
        Document document = documentMapper.selectById(documentId);
        if (document == null) {
            log.info("document already gone, cleanup skipped: docId={}", documentId);
            return;
        }

        // 1) 索引：先清 ES。失败会抛异常 → 任务重试 → 下次从头再清一遍（每步都幂等）
        chunkIndexService.deleteByDocument(documentId);

        // 2) chunk 行：软删。放在 ES 之后，保证"搜不到"优先于"数据整齐"
        int deletedChunks = chunkService.deleteByDocument(documentId);

        // 3) 原件：best-effort。ObjectStorage.delete 本身不抛异常（幂等，失败只记日志），
        //    所以它不会拖累整个清理任务的重试——孤儿对象由后续的对账处理。
        if (document.getFileKey() != null && !document.getFileKey().isBlank()) {
            objectStorage.delete(document.getFileKey());
        }

        // 4) 落终态：DELETING → DELETED + 写逻辑删除标记。
        //    这一步必须最后做：它一执行，文档就从所有查询里消失了，
        //    再想靠 documentId 找到关联数据只能扫任务表。
        boolean finalized = documentStateService.finishDelete(documentId);

        log.info("document cleanup finished: docId={}, deletedChunks={}, finalized={}",
                documentId, deletedChunks, finalized);
    }
}
