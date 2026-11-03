package com.knowledgehub.evaluation.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 一次评测运行。
 *
 * 这张实体同时承担三个角色，这不是设计失误，而是有意的：
 *   1) 落库记录（指标汇总）；
 *   2) 异步任务的"任务清单"——线程池里跑的那次执行，入参只有 runId，
 *      其余全部从这一行读出来。这与第 5 周"document_tasks 是真相、
 *      MQ 只是触发信号"是同一条原则：执行所需的一切必须持久化，
 *      否则进程重启后那次运行就永远停在 RUNNING，而且没人知道它原本要跑什么；
 *   3) 客户端轮询的对象（case_done / status）。
 *
 * 状态更新为什么用 updateById 而不是条件 UPDATE：
 *   唯一的写入者是单个后台线程，不存在两个执行者抢同一行的场景。
 *   第 3/5 周之所以必须写 CAS，是因为有多个 worker/多个请求并发写同一行；
 *   这里没有并发，加条件只会让代码看起来更"安全"而实际没有保护任何东西。
 *
 * 指标列用 BigDecimal 而不是 double：
 *   列类型是 DECIMAL(6,4)，用 double 会在 set 时做一次隐式转换，
 *   0.1 + 0.2 这类二进制表示的误差会在写库时被四舍五入掩盖，
 *   但"读回来和算出来不一致"会让对账变得莫名其妙。
 *   反正是每行几个字段、行数极少，精度优先。
 */
@Getter
@Setter
@TableName("evaluation_runs")
public class EvaluationRun {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long kbId;

    /** 以谁的身份跑题（决定检索时的可访问范围）。 */
    private Long viewerUserId;

    /** 越权题专用的非成员身份；为空表示本次不跑越权题。 */
    private Long outsiderUserId;

    private String dataset;

    private String datasetHash;

    private String mode;

    private Integer topK;

    private Integer mainCutoffK;

    private Boolean withGeneration;

    private String status;

    private Integer caseTotal;

    /** 实际参与指标计算的题数（可打分且 ground truth 解析成功）。 */
    private Integer caseScorable;

    private Integer caseUnresolved;

    private Integer caseDone;

    private BigDecimal recallAtK;

    private BigDecimal mrr;

    /** JSON 数组：[{"k":1,"recall":..,"mrr":..}, ...] */
    private String metricsByCutoff;

    private BigDecimal refusalAccuracy;

    private BigDecimal citationPrecision;

    private BigDecimal citationRecall;

    private Integer leakCount;

    private Integer promptLeakCount;

    /** JSON：运行当时的检索/上下文/切分配置快照。 */
    private String configSnapshot;

    private String errorMessage;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}
