package com.knowledgehub.document.task.dto;

import com.knowledgehub.document.task.enums.TaskType;

/**
 * 处理器（DocumentTaskHandler）的输入上下文。
 *
 * 只暴露定位与"本次任务的输入"，不暴露任务实体的可变字段（status / attemptCount）：
 *   处理器要做的只是"按这份输入处理 documentId 对应的文档"。
 *   至于重试几次、当前什么状态，那是调度框架（DocumentTaskProcessor）的职责。
 *   上下文越窄，换处理器实现时越不容易耦合调度细节。
 *
 * 第 8 周加了两个字段，都是"处理器必须知道、但自己查不到"的输入：
 *   docVersion —— 要写入索引的版本号。处理器不能回查 documents 表，理由见 V7 脚本注释。
 *   type       —— 让处理器能在日志里标明自己在干哪类活（同一份日志里 PARSE 与 CLEANUP 混杂时，
 *                 只看 documentId 分不清是哪条链路出的问题）。
 */
public record DocumentTaskContext(
        Long taskId,
        Long documentId,
        TaskType type,
        int docVersion) {
}
