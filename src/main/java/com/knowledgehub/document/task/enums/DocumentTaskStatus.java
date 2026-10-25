package com.knowledgehub.document.task.enums;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 文档处理任务自身的状态机。
 *
 * 为什么任务要单独一套状态机，而不是复用 documents.status：
 *   两者描述的对象不同。documents.status 回答"文档在业务生命周期里走到哪了"
 *   （UPLOADED → QUEUED → PROCESSING → INDEXING → READY）；
 *   document_tasks.status 回答"这一次调度任务走到哪了"。
 *   一个文档可能经历多次任务（首次入队、失败重试、第 8 周重建索引），
 *   每次任务都有自己独立的 PENDING → 终态 的旅程。混在一起会让"重试"这件事
 *   既推进文档状态又推进任务状态，两套状态互相打架。
 *
 * 迁移图（→ 表示允许）：
 *   PENDING     → PROCESSING, FAILED
 *   PROCESSING  → SUCCEEDED, RETRY_WAIT, FAILED
 *   RETRY_WAIT  → PENDING              （扫描器触发重试时改回 PENDING）
 *   SUCCEEDED   → （终态）
 *   FAILED      → （终态）
 *
 * 为什么 RETRY_WAIT 不能直接到 PROCESSING：
 *   重试的触发点是扫描器，它先"改回 PENDING"再重新投递消息；
 *   消费者只负责从 PENDING 领取。把 RETRY_WAIT 和 PENDING 分开，
 *   才能用一个状态字段同时表达"在等重试"和"已就绪待领取"两种语义，
 *   也让扫描器的查询条件（status = RETRY_WAIT）与消费者的领取条件
 *   （status = PENDING）各自保持干净。
 */
public enum DocumentTaskStatus {

    PENDING,
    PROCESSING,
    RETRY_WAIT,
    SUCCEEDED,
    FAILED;

    private static final Map<DocumentTaskStatus, Set<DocumentTaskStatus>> ALLOWED_TRANSITIONS;

    static {
        Map<DocumentTaskStatus, Set<DocumentTaskStatus>> transitions =
                new EnumMap<>(DocumentTaskStatus.class);
        transitions.put(PENDING, EnumSet.of(PROCESSING, FAILED));
        transitions.put(PROCESSING, EnumSet.of(SUCCEEDED, RETRY_WAIT, FAILED));
        transitions.put(RETRY_WAIT, EnumSet.of(PENDING));
        transitions.put(SUCCEEDED, EnumSet.noneOf(DocumentTaskStatus.class));
        transitions.put(FAILED, EnumSet.noneOf(DocumentTaskStatus.class));
        ALLOWED_TRANSITIONS = Collections.unmodifiableMap(transitions);
    }

    public boolean isTerminal() {
        return ALLOWED_TRANSITIONS.get(this).isEmpty();
    }

    /**
     * 从数据库字符串还原枚举。未知值只进日志、不泄漏给客户端（与 DocumentStatus.parse 同理）。
     */
    public static DocumentTaskStatus parse(String value) {
        if (value != null) {
            for (DocumentTaskStatus status : values()) {
                if (status.name().equals(value)) {
                    return status;
                }
            }
        }
        throw new BusinessException(
                ErrorCode.INTERNAL_ERROR,
                "unknown document task status in database: " + value);
    }
}
