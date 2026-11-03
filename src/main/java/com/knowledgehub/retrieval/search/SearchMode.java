package com.knowledgehub.retrieval.search;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;

/**
 * 三种检索模式。
 *
 * 为什么保留 KEYWORD 与 VECTOR 两个"单路"模式，而不是只对外提供 HYBRID：
 *   1) 第 10 周评测要做"纯向量 / 纯 BM25 / RRF"三组对比，没有单路模式就无法产出对比数据；
 *   2) 排查问题时必须能分辨"是某一路召不回来"还是"融合策略不对"。
 *   只有 HYBRID 一个入口的话，召回率掉了只能靠猜。
 */
public enum SearchMode {

    /** 纯 BM25 全文检索（IK 分词）。擅长精确词、专有名词、错误码这类字面匹配。 */
    KEYWORD,

    /** 纯 kNN 向量检索。擅长同义改写、语义相近但用词不同的表达。 */
    VECTOR,

    /** 两路并行 + RRF 融合。生产默认。 */
    HYBRID;

    /**
     * 解析客户端传入的模式，大小写不敏感。
     *
     * 为什么非法值抛 400 而不是回退到默认值：
     *   回退会让"我把 mode 拼错了"表现为"结果和预期不一样"，用户很难归因。
     *   直接 400 并且把可选值列在错误信息里，一次就改对了。
     */
    public static SearchMode parse(String value) {
        if (value == null || value.isBlank()) {
            return HYBRID;
        }
        for (SearchMode mode : values()) {
            if (mode.name().equalsIgnoreCase(value.trim())) {
                return mode;
            }
        }
        throw new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                "unknown search mode: " + value + ", expected one of KEYWORD/VECTOR/HYBRID");
    }
}
