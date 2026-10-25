package com.knowledgehub.document.task.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * 文档处理任务的调度参数。
 *
 * 全部集中在 knowledgehub.task 前缀下，而不是散落在 spring.rabbitmq 里：
 *   最大尝试次数、退避时间、扫描间隔都是"业务调度策略"，与"连哪个 broker、
 *   端口多少"这类基础设施配置不是一个层次。混在一起，运维改 RabbitMQ 连接串时
 *   会误碰业务参数，评审时也不容易看出"3 次重试"这个业务决策藏在哪里。
 *
 * 每个字段都给默认值：本地开发不开 docker-compose 里的 rabbitmq 也能启动应用，
 * 调度参数走默认值即可，不强迫开发者在本地配一堆环境变量。
 */
@Validated
@ConfigurationProperties(prefix = "knowledgehub.task")
public class TaskProperties {

    /** 最大尝试次数（含第一次）。超过后任务进死信、文档标 FAILED。 */
    @Min(1)
    private int maxAttempts = 3;

    /** 指数退避基数：第 1 次失败后的等待时长。 */
    @NotNull
    private Duration retryBaseDelay = Duration.ofSeconds(30);

    /** 指数退避封顶：单次等待不超过该值。 */
    @NotNull
    private Duration retryMaxDelay = Duration.ofMinutes(5);

    /** 重试扫描器的执行间隔。 */
    @NotNull
    private Duration retryScanInterval = Duration.ofSeconds(30);

    /** PENDING 孤儿任务的兜底阈值：入队后超过该时长仍未被消费则重新投递。 */
    @NotNull
    private Duration orphanRescanAfter = Duration.ofSeconds(60);

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public Duration getRetryBaseDelay() {
        return retryBaseDelay;
    }

    public void setRetryBaseDelay(Duration retryBaseDelay) {
        this.retryBaseDelay = retryBaseDelay;
    }

    public Duration getRetryMaxDelay() {
        return retryMaxDelay;
    }

    public void setRetryMaxDelay(Duration retryMaxDelay) {
        this.retryMaxDelay = retryMaxDelay;
    }

    public Duration getRetryScanInterval() {
        return retryScanInterval;
    }

    public void setRetryScanInterval(Duration retryScanInterval) {
        this.retryScanInterval = retryScanInterval;
    }

    public Duration getOrphanRescanAfter() {
        return orphanRescanAfter;
    }

    public void setOrphanRescanAfter(Duration orphanRescanAfter) {
        this.orphanRescanAfter = orphanRescanAfter;
    }
}
