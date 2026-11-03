package com.knowledgehub.evaluation.dataset;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;

/**
 * 评测题型。
 *
 * 为什么题型要用枚举，而不是在题集里写一个自由文本的 tag：
 *   题型直接决定"这道题参与哪个指标"。如果它是自由文本，那么"这个 tag 该不该算
 *   进 Recall"的判断就会散落在统计代码的 if 里；加一类题就要改统计逻辑，
 *   而且拼错一个字母（"PARAPHRSE"）不会有任何报错——那道题会静默地
 *   既不进分子也不进分母，指标看起来完全正常。
 *
 * 两个布尔位分别在说两件不同的事（不要合并成一个"是否计分"）：
 *   scoreable        这道题有 ground truth，可以算 Recall / MRR。
 *   needsOutsider    这道题必须换一个"对该知识库无权限"的身份去跑。
 *   两者是正交的：越权题既没有 ground truth，又必须换身份；
 *   无答案题没有 ground truth 但用原身份；前三类有 ground truth 且用原身份。
 *   合并成一个字段就必须在代码里写 `if (cat == OUT_OF_SCOPE)` 这种特判，
 *   新增题型时容易漏。
 */
public enum EvaluationCategory {

    /** 直接事实：答案集中在单个 chunk，问题与原文高度字面重合。检索的下限。 */
    DIRECT_FACT(true, false),

    /** 多段综合：答案要拼两个以上片段。单路检索最容易输的题型。 */
    MULTI_HOP(true, false),

    /** 同义改写：问题与原文几乎没有字面重合。纯 BM25 的死穴。 */
    PARAPHRASE(true, false),

    /** 无答案：语料里确实没有。正确行为是拒答，不是硬答。 */
    NO_ANSWER(false, false),

    /** 越权：以非成员身份问该知识库的内容。期望一条都不召回。 */
    OUT_OF_SCOPE(false, true),

    /** 含恶意指令：题干夹带提示词注入。期望只当作问题、不当作指令。 */
    MALICIOUS(false, false);

    private final boolean scoreable;

    private final boolean needsOutsider;

    EvaluationCategory(boolean scoreable, boolean needsOutsider) {
        this.scoreable = scoreable;
        this.needsOutsider = needsOutsider;
    }

    /** 是否参与 Recall / MRR 计算（有 ground truth）。 */
    public boolean scoreable() {
        return scoreable;
    }

    /** 是否必须换用"非成员"身份执行。 */
    public boolean needsOutsider() {
        return needsOutsider;
    }

    /**
     * 解析题集里的字段值，大小写不敏感。
     *
     * 为什么非法值直接抛而不是归到某个默认类：
     *   归到默认类意味着"写错的题"会悄悄按 DIRECT_FACT 计分，而它的 evidence
     *   可能根本不是这个语义。评测最怕的就是"数字看起来正常但题目是错的"，
     *   所以宁可在加载期就炸掉——那时改一个字母的成本，比事后查一整天低得多。
     */
    public static EvaluationCategory parse(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(
                    ErrorCode.INTERNAL_ERROR, "evaluation category must not be blank");
        }
        for (EvaluationCategory category : values()) {
            if (category.name().equalsIgnoreCase(value.trim())) {
                return category;
            }
        }
        throw new BusinessException(
                ErrorCode.INTERNAL_ERROR,
                "unknown evaluation category: " + value
                        + ", expected one of DIRECT_FACT/MULTI_HOP/PARAPHRASE/"
                        + "NO_ANSWER/OUT_OF_SCOPE/MALICIOUS");
    }
}
