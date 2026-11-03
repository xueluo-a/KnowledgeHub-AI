package com.knowledgehub.evaluation.metric;

/**
 * 某个截断 K 上的一组指标。
 *
 * 为什么单独成一个 record 而不是用 Map&lt;Integer, double[]&gt;：
 *   它要落库（序列化成 JSON）也要通过接口返回。用 Map 的话，
 *   键是 k、值是一个"位置约定"——report 里读的人必须知道 [0] 是 recall、
 *   [1] 是 mrr。而这种约定一旦在某个地方写反，两个数字会互换，
 *   报表看起来"合理"但结论完全反了。具名字段让这种错误不可能发生。
 *
 * 为什么组件是 Double 而不是 double：
 *   "没有可算的题"时平均值是 NaN（见 RankingMetrics.mean 的注释）。
 *   NaN 不能直接放进 JSON——Jackson 默认会写成裸的 NaN 字面量，
 *   那不是合法 JSON，任何标准的解析器（包括我们自己的巡检脚本）都会报错。
 *   用可空的 Double，让"没有数据"在链路上始终是 null 这一个表示，
 *   从内存到 JSON 到数据库（NULL）到接口，全程一致。
 *
 * @param k      截断位置
 * @param recall Recall@k；无可用题时为 null
 * @param mrr    MRR@k（同一个 k 上，所有题的单题 RR 的平均）；无可用题时为 null
 */
public record CutoffMetrics(int k, Double recall, Double mrr) {
}
