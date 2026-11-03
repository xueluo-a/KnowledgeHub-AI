package com.knowledgehub.document.task.service;

import com.knowledgehub.document.entity.Document;
import com.knowledgehub.document.task.dto.TaskMessage;

/**
 * 文档任务的入队接口。
 *
 * 入队 = 三件事在同一个事务里完成：
 *   ① 写任务行（PENDING）；
 *   ② 推进文档状态到 QUEUED；
 *   ③（上传场景）连同文档行一起落库。
 * 事务提交后，由调用方把返回的 TaskMessage 投递给 MQ（投递在事务外，
 * 因为网络 IO 不能进事务，见 DocumentServiceImpl 的相关注释）。
 */
public interface DocumentTaskService {

    /**
     * 上传场景：新建文档（UPLOADED）+ 写任务（PENDING）+ 推进到 QUEUED，三件事同一事务。
     *
     * @param document 已填充业务字段、尚未入库的文档（id 为空，状态应为 UPLOADED）
     * @return 待投递的任务消息
     */
    TaskMessage enqueueNewDocument(Document document);

    /**
     * 重试场景：对已 FAILED 的文档重新入队（写新任务 + 推进 FAILED→QUEUED）。
     *
     * @param docId 文档 id，调用方需已确认其为 FAILED 且当前用户有权限
     * @return 待投递的任务消息
     */
    TaskMessage enqueueRetry(Long docId);

    /**
     * 重建索引场景（第 8 周）：对 READY 或 FAILED 的文档重新跑一遍完整处理链。
     *
     * 与 enqueueRetry 的区别不只是"允许的来源状态更多"，还有版本号语义：
     *   重建会把 doc_version +1，于是索引里已经在跑的旧版本任务会被判定为过期并丢弃。
     *   重试则沿用当前版本——它只是"同一次索引又失败了一次"，不存在更新的版本。
     *
     * @param docId 文档 id，调用方需已确认状态为 READY 或 FAILED 且当前用户有权限
     * @return 待投递的任务消息
     */
    TaskMessage enqueueReindex(Long docId);

    /**
     * 删除清理场景（第 8 周）：写一条 CLEANUP 任务，由清理处理器删除 chunk 与索引文档。
     *
     * 为什么本方法不推进文档状态：
     *   调用它的 DocumentService.delete 已经把文档推到了 DELETING（这是"删除已受理"的对外承诺），
     *   再推一次 QUEUED 既非法（DELETING 只能到 DELETED）也没有意义——
     *   CLEANUP 任务不需要文档处于"排队等待处理"状态。
     *
     * @param docId 文档 id，调用方需已把状态推到 DELETING
     * @return 待投递的任务消息
     */
    TaskMessage enqueueCleanup(Long docId);
}
