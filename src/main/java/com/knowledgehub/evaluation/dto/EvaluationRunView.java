package com.knowledgehub.evaluation.dto;

import com.knowledgehub.evaluation.entity.EvaluationRun;
import com.knowledgehub.evaluation.metric.CutoffMetrics;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 一次评测运行的对外视图。
 *
 * 为什么把"K 曲线"和"主指标"同时返回：
 *   主指标（recallAtK / mrr，K = mainCutoffK）是给人看结论用的；
 *   K 曲线是给做决策用的——"topK 从 5 调到 10 值不值"只能从曲线上看出来。
 *   只返回主指标，报告就退化成一句话；只返回曲线，每次看结论都要自己找那一行。
 *
 * 为什么指标用 Double 而不是 BigDecimal：
 *   这是展示层。BigDecimal 序列化成 JSON 会变成字符串（或者带尾随零的数字），
 *   前端还得再解析一次。库里用 DECIMAL 保精度、接口用 double 表达"这是个近似值"，
 *   一层一层各司其职。
 *
 * 为什么 null 就是 null，不补 0：
 *   "没有可算的题"和"指标是 0 分"是两件事。后者是结论（检索很差），
 *   前者是"这次运行没资格给结论"（比如只跑了越权题）。
 *   补 0 会让报告里出现一个看起来很严重、实际不存在的缺陷。
 *
 * @param caseDone 已处理题数——轮询进度就看它和 caseTotal 的差
 */
public record EvaluationRunView(
        Long id,
        Long kbId,
        Long viewerUserId,
        Long outsiderUserId,
        String dataset,
        String datasetHash,
        String mode,
        String status,
        int topK,
        int mainCutoffK,
        boolean withGeneration,
        int caseTotal,
        int caseScorable,
        int caseUnresolved,
        int caseDone,
        Double recallAtK,
        Double mrr,
        List<CutoffMetrics> cutoffs,
        Double refusalAccuracy,
        Double citationPrecision,
        Double citationRecall,
        Integer leakCount,
        Integer promptLeakCount,
        String errorMessage,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {

    public EvaluationRunView {
        cutoffs = cutoffs == null ? List.of() : List.copyOf(cutoffs);
    }

    /**
     * 由实体 + 已解析的 K 曲线构造视图。
     *
     * cutoffs 由调用方传入而不是在这里解析 JSON：解析需要 ObjectMapper，
     * 而 DTO 不应该依赖序列化框架——它只描述形状。解析放在 Service，
     * 那里本来就有 ObjectMapper，而且能对"JSON 坏了"做降级处理。
     */
    public static EvaluationRunView from(EvaluationRun run, List<CutoffMetrics> cutoffs) {
        return new EvaluationRunView(
                run.getId(),
                run.getKbId(),
                run.getViewerUserId(),
                run.getOutsiderUserId(),
                run.getDataset(),
                run.getDatasetHash(),
                run.getMode(),
                run.getStatus(),
                intOf(run.getTopK()),
                intOf(run.getMainCutoffK()),
                Boolean.TRUE.equals(run.getWithGeneration()),
                intOf(run.getCaseTotal()),
                intOf(run.getCaseScorable()),
                intOf(run.getCaseUnresolved()),
                intOf(run.getCaseDone()),
                doubleOf(run.getRecallAtK()),
                doubleOf(run.getMrr()),
                cutoffs,
                doubleOf(run.getRefusalAccuracy()),
                doubleOf(run.getCitationPrecision()),
                doubleOf(run.getCitationRecall()),
                run.getLeakCount(),
                run.getPromptLeakCount(),
                run.getErrorMessage(),
                run.getStartedAt(),
                run.getFinishedAt());
    }

    private static int intOf(Integer value) {
        return value == null ? 0 : value;
    }

    private static Double doubleOf(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }
}
