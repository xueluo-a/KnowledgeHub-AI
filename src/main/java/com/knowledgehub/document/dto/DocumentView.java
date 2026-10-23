package com.knowledgehub.document.dto;

import com.knowledgehub.document.entity.Document;

import java.time.LocalDateTime;

/**
 * 文档对外视图。
 *
 * errorMessage 为什么对外暴露、errorCode 却单独区分：
 *   前端需要在文档卡片上显示"处理失败：文件已损坏"这类可读原因，
 *   所以 errorMessage 要给；errorCode 供前端做分支（比如"超过大小限制"引导用户换文件，
 *   "解析失败"引导用户重新上传），两者用途不同，不能只给一个。
 *   注意第 6 周写入 errorMessage 时要过滤掉堆栈、绝对路径这类内部细节——
 *   它是给用户看的字段，不是日志字段。
 *
 * docVersion 不对外：它是索引一致性的内部协调字段，客户端拿到也没有可执行的语义，
 * 暴露出去反而会诱使前端拿它做乐观锁判断（而真正的并发控制是 CAS，在前端视野之外）。
 */
public record DocumentView(
        Long id,
        Long kbId,
        String name,
        String docType,
        String status,
        String errorCode,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public static DocumentView from(Document document) {
        return new DocumentView(
                document.getId(),
                document.getKbId(),
                document.getName(),
                document.getDocType(),
                document.getStatus(),
                document.getErrorCode(),
                document.getErrorMessage(),
                document.getCreatedAt(),
                document.getUpdatedAt());
    }
}
