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
 * 一次运行下的单题结果。
 *
 * 为什么这个实体用 setter 逐个赋值，而不是一次性构造完整对象：
 *   与第 9 周的 MessageSource 不同——那里的实体必须"拿到 messageId 后一次构造完整"，
 *   因为它是不可变的事实记录。而这里的行是"边跑边填"的：检索完填检索指标，
 *   生成阶段再填引用指标。强行一次构造完整，就得把生成阶段的结果也先算完再落库，
 *   而那意味着生成阶段失败时连检索指标都丢了。
 *   允许分两段填，正是为了让"只跑检索阶段"也是一个完整的、可用的结果。
 *
 * scorable / resolved 两个布尔位都保留，不做成一个：
 *   它们回答的是不同问题。scorable 是题目属性（这道题的题型有没有 ground truth），
 *   resolved 是数据属性（这次运行有没有成功把 ground truth 落到 chunk 上）。
 *   合成一个，报告里就说不清"这 8 道题没算进指标"到底是因为题型本来就不算，
 *   还是因为语料没导入——前者是预期行为，后者是故障。
 */
@Getter
@Setter
@TableName("evaluation_case_results")
public class EvaluationCaseResult {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long runId;

    private String caseId;

    private String category;

    private String question;

    /** 题型是否有 ground truth（DIRECT_FACT/MULTI_HOP/PARAPHRASE 为 true）。 */
    private Boolean scorable;

    /** ground truth 是否成功落到 chunk 上。 */
    private Boolean resolved;

    private Integer relevantTotal;

    /** 落在 mainCutoffK 内的相关 chunk 数。 */
    private Integer relevantHit;

    /** 第一个相关结果的排名；null 表示 mainCutoffK 内未命中。 */
    private Integer firstRank;

    private BigDecimal recall;

    private BigDecimal reciprocalRank;

    private Boolean refused;

    private Integer citationCount;

    private Integer citationHit;

    private Integer unknownCitationCount;

    private Boolean leaked;

    private Boolean promptLeaked;

    /** 被评测知识库内召回到的 chunkId，逗号分隔、按相关度降序。 */
    private String retrieved;

    private Integer elapsedMs;

    private String errorMessage;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
