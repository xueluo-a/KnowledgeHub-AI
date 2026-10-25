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
}
