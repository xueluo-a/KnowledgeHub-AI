package com.knowledgehub.document.task.dto;

/**
 * 任务消息体：在"入队 → MQ → 消费"整条链路上传递的载荷。
 *
 * 为什么不直接把 DocumentTask 整个实体塞进消息：
 *   实体里有 status / attempt_count / available_at 这些会被不断修改的字段，
 *   把它们快照进消息只会制造"消息里的状态"和"表里的状态"两套真相。
 *   消息里只放定位任务所需的最小信息（taskId + documentId），
 *   真正的状态以消费时重新查表为准 —— 表是唯一权威。
 *
 * idempotencyKey 放进消息是为了日志串联：任何一次投递、消费、重试
 * 都能顺着它回到同一次入队，排查时不用在消息体和表之间来回对。
 */
public record TaskMessage(
        Long taskId,
        Long documentId,
        String idempotencyKey) {
}
