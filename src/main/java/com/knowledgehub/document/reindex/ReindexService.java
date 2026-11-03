package com.knowledgehub.document.reindex;

import com.knowledgehub.document.reindex.dto.ReindexResult;

/**
 * 索引重建入口（第 8 周）。
 *
 * 为什么要有"重建"这件事：
 *   索引是派生数据。切分策略改了、Embedding 模型换了、mapping 加了字段、
 *   或者 ES 与 MySQL 因为某次写入失败而不一致——这些情况下唯一可靠的做法是
 *   丢掉索引、从原始文档重新生成。一个不能重建的派生索引，等于把索引当成了真相，
 *   而真相只能是 documents + document_chunks。
 *
 * 为什么重建走"重新入队任务"而不是"直接遍历 chunk 重写 ES"：
 *   直接写索引只能修正 ES，修不了"切分策略变了需要重新切分"这一类问题。
 *   重新入队走的是与上传完全相同的处理链（读原件 → 解析 → 切分 → 索引），
 *   一条代码路径、一种行为，不会出现"重建出来的索引和上传时不一样"。
 *   代价是重建更慢（要重新解析 PDF），但重建是低频运维动作，慢没有关系。
 *
 * 为什么不加 @Transactional 在接口层要求：
 *   每个文档的入队各自是一个短事务（见 DocumentTaskService.enqueueReindex），
 *   整批不做大事务。一批一千篇文档的大事务会长时间持锁，期间任何人上传都被挡住；
 *   而且中途失败会全部回滚，用户看到"一篇都没受理"，实际已经跑了一半。
 */
public interface ReindexService {

    /**
     * 重建单个文档的索引。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) 文档不存在或无权访问（越权按 404 处理，防资源枚举）/
     *         CONFLICT(409) 文档当前状态不允许重建（只有 READY / FAILED 可以）
     */
    ReindexResult reindexDocument(Long userId, Long docId);

    /**
     * 重建整个知识库的索引。
     *
     * 权限要求 OWNER：重建会重写整个库的派生数据，耗时长、成本高（要调 embedding API），
     * 一个被授予 EDITOR 的普通成员不该能触发全库级别的操作。
     *
     * @throws com.knowledgehub.common.exception.BusinessException
     *         RESOURCE_NOT_FOUND(404) 知识库不存在或无权访问 / FORBIDDEN(403) 非 OWNER
     */
    ReindexResult reindexKnowledgeBase(Long userId, Long kbId);
}
