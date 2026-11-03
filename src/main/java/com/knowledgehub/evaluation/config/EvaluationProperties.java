package com.knowledgehub.evaluation.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.List;

/**
 * 评测配置。
 *
 * 为什么单独一个前缀 knowledgehub.evaluation，而不是塞进 retrieval / chat：
 *   评测是"度量检索与问答质量"的横向能力，它同时读检索参数、上下文参数、切分参数，
 *   但自己只有几个旋钮（题集位置、K 列表、并发度）。混进 retrieval 会让
 *   "改检索配置"和"跑评测"这两件事在配置层面纠缠，运维改一个 toplK 时
 *   看到一堆评测参数，容易误改。
 */
@Validated
@ConfigurationProperties(prefix = "knowledgehub.evaluation")
public class EvaluationProperties {

    /**
     * 题集位置。支持 Spring 的 Resource 前缀，默认从 classpath 读。
     *
     * 用 Resource 而不是写死 classpath：把题集放在磁盘上（file:...）是
     * "改一道题、重跑、看指标变没变"这种快速迭代的常见需求，
     * 那样改完不用重新打包。默认仍走 classpath，因为日常运行时它就在包里。
     */
    @NotBlank
    private String datasetLocation = "classpath:evaluation/cases.yaml";

    /**
     * 语料目录。加载器要用它做两件事：
     *   1) 校验题集引用的文档都真实存在（防止改了文件名忘了改题集）；
     *   2) 校验每个 excerpt 在对应语料里"存在且只出现一次"。
     */
    @NotBlank
    private String corpusLocation = "classpath:evaluation/corpus";

    /**
     * 要输出指标的 K 列表。
     *
     * 为什么要一个列表而不是一个 K：
     *   决定 topK 取多大，靠的是"边际收益"——Recall@1→@5 涨得多说明前几名不够准，
     *   @5→@10 几乎不涨说明再往下召回也没用。只有一个 K 就看不出这条曲线，
     *   而调参的全部依据就在这条曲线上。
     *   这比"跑 4 次不同 topK 的评测"便宜得多：一次检索取 max(K) 条，
     *   在内存里按不同 K 截断算指标即可（见 RankingMetrics 的用法）。
     */
    private List<Integer> cutoffs = List.of(1, 3, 5, 10);

    /**
     * 单次运行允许的最大题数。
     *
     * 存在的意义不是防用户，是防"题集被误合并成几千题"：一次运行要跑
     * 题数 × 1 次检索，开了生成阶段还要题数 × 1 次付费模型调用。
     * 一个手滑的 merge 会让成本在无人察觉的情况下放大十倍。
     */
    @Min(1)
    private int maxCases = 200;

    /**
     * 评测线程池：核心 1、最大 1、队列 2。
     *
     * 为什么是 1 而不是"跟 CPU 核数挂钩"：
     *   评测是串行的诊断活动，不是吞吐型业务。并发跑两次评测会让两次检索
     *   互相争抢 ES 与数据库，把"延迟"这个观测值搅浑——而延迟恰恰是
     *   第 11 周压测要看的指标之一。串行执行的代价是"同时提交两次要排队"，
     *   这对一个运维操作完全可以接受。
     *   队列 2 意味着第三个并发提交会被拒绝（AbortPolicy），
     *   而不是无限堆积——无限队列会让提交方以为任务已受理，实际在排队。
     */
    @Min(1)
    private int executorCoreSize = 1;

    @Min(1)
    private int executorMaxSize = 1;

    @Min(0)
    private int executorQueueCapacity = 2;

    public String getDatasetLocation() {
        return datasetLocation;
    }

    public void setDatasetLocation(String datasetLocation) {
        this.datasetLocation = datasetLocation;
    }

    public String getCorpusLocation() {
        return corpusLocation;
    }

    public void setCorpusLocation(String corpusLocation) {
        this.corpusLocation = corpusLocation;
    }

    public List<Integer> getCutoffs() {
        return cutoffs;
    }

    public void setCutoffs(List<Integer> cutoffs) {
        this.cutoffs = cutoffs;
    }

    public int getMaxCases() {
        return maxCases;
    }

    public void setMaxCases(int maxCases) {
        this.maxCases = maxCases;
    }

    public int getExecutorCoreSize() {
        return executorCoreSize;
    }

    public void setExecutorCoreSize(int executorCoreSize) {
        this.executorCoreSize = executorCoreSize;
    }

    public int getExecutorMaxSize() {
        return executorMaxSize;
    }

    public void setExecutorMaxSize(int executorMaxSize) {
        this.executorMaxSize = executorMaxSize;
    }

    public int getExecutorQueueCapacity() {
        return executorQueueCapacity;
    }

    public void setExecutorQueueCapacity(int executorQueueCapacity) {
        this.executorQueueCapacity = executorQueueCapacity;
    }
}
