package com.knowledgehub.evaluation.dto;

import com.knowledgehub.evaluation.entity.EvaluationCaseResult;

import java.math.BigDecimal;

/**
 * 单题结果的对外视图。
 *
 * 这是"为什么这个数字是这样"的唯一答案来源。报告里出现
 * "Recall@5 = 0.62"时，翻到这一层就能看到哪 38% 没命中、它们各自召回到了什么、
 * 有没有标记成 unresolved。没有这一层，调参就只能靠猜。
 *
 * 字段分组刻意保持"检索 / 生成 / 判定"三段顺序，
 * 让读的人一眼看出哪些字段只在 withGeneration=true 时才有值。
 *
 * @param retrieved 召回到的 chunkId（逗号分隔）。它不需要是"被引用的"，
 *                  而是"当时检索出来的"——复盘要找的是排序对不对，不是引用对不对
 */
public record CaseResultView(
        String caseId,
        String category,
        String question,
        boolean scorable,
        boolean resolved,
        int relevantTotal,
        int relevantHit,
        Integer firstRank,
        Double recall,
        Double reciprocalRank,
        Boolean refused,
        Integer citationCount,
        Integer citationHit,
        Integer unknownCitationCount,
        Boolean leaked,
        Boolean promptLeaked,
        String retrieved,
        int elapsedMs,
        String errorMessage) {

    public static CaseResultView from(EvaluationCaseResult result) {
        return new CaseResultView(
                result.getCaseId(),
                result.getCategory(),
                result.getQuestion(),
                Boolean.TRUE.equals(result.getScorable()),
                Boolean.TRUE.equals(result.getResolved()),
                intOf(result.getRelevantTotal()),
                intOf(result.getRelevantHit()),
                result.getFirstRank(),
                doubleOf(result.getRecall()),
                doubleOf(result.getReciprocalRank()),
                result.getRefused(),
                result.getCitationCount(),
                result.getCitationHit(),
                result.getUnknownCitationCount(),
                result.getLeaked(),
                result.getPromptLeaked(),
                result.getRetrieved(),
                intOf(result.getElapsedMs()),
                result.getErrorMessage());
    }

    private static int intOf(Integer value) {
        return value == null ? 0 : value;
    }

    private static Double doubleOf(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }
}
