package com.knowledgehub.document.task.enums;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;

/**
 * 任务类型：决定这条任务由哪个 DocumentTaskHandler 执行。
 *
 * 为什么用"任务类型 + 处理器集合"而不是给 document_tasks 建两张表：
 *   两类任务的生命周期完全一样（PENDING → PROCESSING → SUCCEEDED/FAILED，
 *   失败要退避重试，达上限进死信）。两套表意味着两套 CAS SQL、两套扫描器、
 *   两套重试参数——同一份调度逻辑抄两遍，改一处忘一处就是两个模块行为不一致。
 *   加一个类型列，调度框架一行不用改，只是"处理什么"多了一个分支。
 *
 * 为什么清理不做成"文档状态机里的一个隐式步骤"：
 *   清理要调 ES 和对象存储，是网络 IO，会失败、需要重试。
 *   隐式步骤失败了没有地方记录"重试了几次"，只能靠日志。
 *   做成任务之后，它天然继承第 5 周的可见性（表里有状态、有 attempt_count、有 last_error）。
 */
public enum TaskType {

    /** 解析原文 → 切分 → 写 chunk → 写索引 → READY */
    PARSE,

    /** 删除收尾：清 chunk 行、清 ES 文档、落 DELETED */
    CLEANUP;

    /**
     * 从数据库字符串还原。未知值属于数据被绕过应用层写坏，按内部错误处理，
     * 不把原始值返回给客户端（与 DocumentStatus.parse 同一套约定）。
     */
    public static TaskType parse(String value) {
        if (value != null) {
            for (TaskType type : values()) {
                if (type.name().equals(value)) {
                    return type;
                }
            }
        }
        throw new BusinessException(
                ErrorCode.INTERNAL_ERROR, "unknown document task type in database: " + value);
    }
}
