package com.knowledgehub.document.task.dto;

/**
 * 处理器（DocumentTaskHandler）的输入上下文。
 *
 * 只暴露两个定位信息，不暴露任务实体的可变字段：
 *   处理器要做的只是"处理 documentId 对应的这份文档"，
 *   taskId 供它打日志关联任务。至于重试几次、当前什么状态，
 *   那是调度框架（DocumentTaskProcessor）的职责，处理器不该也不需要知道。
 *   上下文越窄，将来换处理器实现（第 6 周解析、第 7 周索引）越不容易耦合调度细节。
 */
public record DocumentTaskContext(
        Long taskId,
        Long documentId) {
}
