package com.knowledgehub.document.task.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * document_tasks 表映射。
 *
 * 与 documents 不同，本表没有 deleted 列（不加逻辑删除），原因写在 V5 迁移脚本注释里：
 * 任务表是内部调度/审计记录，需要完整保留历史，且没有"删除后重建同名"的语义。
 *
 * status 用 String 而不是直接映射 DocumentTaskStatus 枚举，理由与 documents.status 一致：
 * 库里出现未知值时应被翻译成"内部错误"并保留完整上下文，
 * 而不是在读取阶段抛一个信息量为零的"没有枚举常量"。
 */
@Getter
@Setter
@TableName("document_tasks")
public class DocumentTask {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long documentId;

    private String idempotencyKey;

    /** 取值必须属于 TaskType：决定由哪个处理器执行（PARSE / CLEANUP）。 */
    private String taskType;

    /**
     * 本次任务要写入索引的文档版本号（入队时从 documents.doc_version 快照）。
     *
     * 为什么在任务行上快照而不是执行时回查文档：见 V7 脚本注释里 T1~T5 的时序。
     * 一句话——执行时回查会读到"更新的版本"，导致旧内容被贴上最新版本号写进 ES，
     * 版本比对彻底失效。
     */
    private Integer docVersion;

    /** 取值必须属于 DocumentTaskStatus，由 DocumentTaskMapper 的 CAS 更新保证。 */
    private String status;

    /** 已尝试次数，领取时原子 +1。 */
    private Integer attemptCount;

    private Integer maxAttempts;

    /** 仅 RETRY_WAIT 时非空：下次允许重试的时间。 */
    private LocalDateTime availableAt;

    private String lastError;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
