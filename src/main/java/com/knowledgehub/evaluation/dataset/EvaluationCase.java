package com.knowledgehub.evaluation.dataset;

import java.util.List;

/**
 * 一道评测题。
 *
 * @param id       稳定标识（如 fact-01）。用它而不是自增序号，是为了让"两次运行里
 *                 同一道题"能对上——评测报告的价值一大半在于横向对比，
 *                 而对比的前提是同一道题有同一个名字。
 * @param category 题型，决定这道题参与哪个指标
 * @param question 题干，原样发给检索层，不做任何改写（改写了就不是在测这套系统了）
 * @param evidence ground truth：可打分类型至少一条；无答案/越权/恶意指令类为空
 */
public record EvaluationCase(
        String id,
        EvaluationCategory category,
        String question,
        List<Evidence> evidence) {

    public EvaluationCase {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    public boolean scoreable() {
        return category.scoreable();
    }
}
