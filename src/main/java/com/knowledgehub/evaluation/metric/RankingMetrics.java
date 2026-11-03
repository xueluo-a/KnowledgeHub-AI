package com.knowledgehub.evaluation.metric;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * 排序类指标的计算。全部是纯函数——没有依赖、没有状态、不碰数据库。
 *
 * 为什么单独抽一个类，而不是写进 EvaluationService：
 *   这几个公式是这个模块里唯一"错了也不会抛异常"的代码。分母少算一个、
 *   未命中当成跳过、K 截断写成 k-1，全都只会让数字偏一点，跑起来毫无异常。
 *   纯函数可以直接用 JUnit 钉住期望值（不启 Spring、不要 Docker），
 *   把这些"静默错误"变成"一定看得见的失败"。第 8 周的 RetryPolicy 是同一个思路。
 *
 * 什么不在这里做：
 *   不在这里查库、不在这里知道题型、不在这里决定"哪些题进分母"。
 *   那些是"评测口径"，属于业务判断，放在 runner 里，一屏能看全。
 */
public final class RankingMetrics {

    private RankingMetrics() {
    }

    /**
     * 前 k 个结果里命中多少个相关项。
     *
     * 为什么要处理 k 大于结果数的情况：检索可能返回不足 k 条（文档少、召回为空）。
     * 不 clamp 的话 subList 会抛 IndexOutOfBounds——而这恰恰是最常见的
     * "知识库里就两三篇文档"的场景，不处理等于这个函数在真实数据上不可用。
     */
    public static int hitCount(List<Long> ranked, Set<Long> relevant, int k) {
        if (ranked == null || relevant == null || relevant.isEmpty() || k <= 0) {
            return 0;
        }
        int limit = Math.min(k, ranked.size());
        int hits = 0;
        for (int i = 0; i < limit; i++) {
            if (relevant.contains(ranked.get(i))) {
                hits++;
            }
        }
        return hits;
    }

    /**
     * Recall@k：前 k 个结果覆盖了多少比例的相关项。
     *
     * 分母是"相关 chunk 的实际数量"，不是"标注的证据条数"。
     * 这个区别很关键：两道题都标了两条证据，但如果两条证据恰好落在同一个
     * chunk 里，相关 chunk 只有 1 个——用证据条数当分母，这两道题的 Recall
     * 上限就只有 0.5，而且永远达不到 1，看上去像"检索不行"。
     *
     * 相关集合为空时返回 0（调用方不应该走到这里，但返回 0 比抛异常安全：
     * 一道标注坏掉的题不该让整次评测中断）。
     */
    public static double recall(List<Long> ranked, Set<Long> relevant, int k) {
        if (relevant == null || relevant.isEmpty()) {
            return 0.0;
        }
        return (double) hitCount(ranked, relevant, k) / relevant.size();
    }

    /**
     * 第一个相关结果的排名，从 1 开始；前 k 个里都没有则返回 0。
     *
     * 用 0 表示"未命中"而不是 -1 或 Integer.MAX_VALUE：
     *   0 是唯一一个"不可能自然出现"的排名（排名从 1 起），
     *   而 -1 与"减一"的运算容易混，MAX_VALUE 参与倒数运算会得到 0 但语义模糊。
     *   调用方只需要写 `rank <= 0` 这一个判断。
     */
    public static int firstRelevantRank(List<Long> ranked, Set<Long> relevant, int k) {
        if (ranked == null || relevant == null || relevant.isEmpty() || k <= 0) {
            return 0;
        }
        int limit = Math.min(k, ranked.size());
        for (int i = 0; i < limit; i++) {
            if (relevant.contains(ranked.get(i))) {
                return i + 1;
            }
        }
        return 0;
    }

    /**
     * 单题 RR：排名的倒数，未命中为 0。
     *
     * 未命中必须是 0 而不是"跳过不参与平均"——这一点是 MRR 最容易被写错的地方。
     * 如果未命中的题被跳过，MRR 就退化成"命中了的题的平均排名倒数"，
     * 分母变小、数值虚高，而且虚高的程度取决于命中率：
     * 一个命中率 20% 的系统和一个命中率 90% 的系统，只要命中的题排得一样靠前，
     * 会得到相同的 MRR。那样这个指标就失去了区分能力。
     */
    public static double reciprocalRank(int rank) {
        return rank <= 0 ? 0.0 : 1.0 / rank;
    }

    /**
     * 算术平均。
     *
     * 空集合返回 NaN 而不是 0.0：0.0 会被读成"表现极差"，
     * 而真实含义是"没有可算的题"。这两件事在报告里必须能分辨，
     * 所以返回 NaN 让调用方把它转成 null（落库为 NULL、接口返回 null），
     * 而不是一个看起来像结果、实际是"没数据"的 0。
     * 这与第 8 周 maxIndexedVersion 用 NaN 表示"无匹配"是同一个判断。
     */
    public static double mean(Collection<Double> values) {
        if (values == null || values.isEmpty()) {
            return Double.NaN;
        }
        double sum = 0.0;
        for (Double value : values) {
            if (value != null && !value.isNaN()) {
                sum += value;
            }
        }
        return sum / values.size();
    }

    /**
     * 把可能为 NaN 的平均值转成"给数据库用"的 BigDecimal 友好的 Double。
     *
     * 数据库列是 DECIMAL(6,4)，写入 NaN 会直接报错（MySQL 不接受非数值）。
     * 所以这一层是必需的，不能省。
     */
    public static Double toNullable(double value) {
        return Double.isNaN(value) ? null : value;
    }
}
