package com.knowledgehub.document.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.document.task.entity.DocumentTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * document_tasks 表数据访问。
 *
 * 所有写状态的 SQL 都手写（不走 Wrapper），理由与 DocumentMapper 一致：
 * 状态变更必须带"期望的当前状态"做条件更新（CAS），Wrapper 写出来难以一眼
 * 看出这是并发控制。本表没有 deleted 列，所以手写 SQL 不需要补 deleted = 0。
 *
 * updated_at 一律由调用方传入：MetaObjectHandler 只对 MyBatis-Plus 自动生成的
 * SQL 生效，手写 XML 是绕过框架的区域，漏写 updated_at 会让更新时间永远停在创建时。
 */
@Mapper
public interface DocumentTaskMapper extends BaseMapper<DocumentTask> {

    /**
     * 领取任务（CAS）：PENDING → PROCESSING，同时 attempt_count 原子 +1。
     *
     * 影响行数为 1 表示"我抢到了这次处理"，为 0 表示任务已被别的消费者领走、
     * 或已经走到终态。这正是防并发领取的关键：两个 worker 同时 claim 同一条任务，
     * 数据库保证只有一个能命中 status = 'PENDING'。
     */
    int claim(@Param("id") Long id, @Param("updatedAt") LocalDateTime updatedAt);

    /** 处理成功：PROCESSING → SUCCEEDED，清空错误信息与重试时间。 */
    int succeed(@Param("id") Long id, @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 处理失败、未达上限：PROCESSING → RETRY_WAIT，记录下次重试时间与失败原因。
     */
    int scheduleRetry(
            @Param("id") Long id,
            @Param("availableAt") LocalDateTime availableAt,
            @Param("lastError") String lastError,
            @Param("updatedAt") LocalDateTime updatedAt);

    /** 最终失败：PROCESSING → FAILED，记录失败原因。 */
    int fail(
            @Param("id") Long id,
            @Param("lastError") String lastError,
            @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 扫描器用：把到期的 RETRY_WAIT 任务改回 PENDING（CAS），清空 available_at。
     * 影响行数为 0 表示它已被别的扫描器实例抢先处理（或状态已变）。
     */
    int markPending(@Param("id") Long id, @Param("updatedAt") LocalDateTime updatedAt);

    /** 扫描器用：查询 available_at 已到期的 RETRY_WAIT 任务。 */
    List<DocumentTask> selectRetryable(
            @Param("now") LocalDateTime now,
            @Param("limit") int limit);

    /** 扫描器用：查询"入队后长时间未被消费"的 PENDING 孤儿任务。 */
    List<DocumentTask> selectOrphanPending(
            @Param("before") LocalDateTime before,
            @Param("limit") int limit);
}
