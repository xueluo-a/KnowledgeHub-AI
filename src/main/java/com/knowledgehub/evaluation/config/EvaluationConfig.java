package com.knowledgehub.evaluation.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 评测模块的装配。
 *
 * 为什么需要 @EnableAsync：
 *   一次评测要跑 60 次检索（开了生成阶段还要 60 次付费模型调用），
 *   耗时从十几秒到几分钟。同步 HTTP 请求等这么久，网关会先超时，
 *   而"接口 504 了但任务其实还在跑"是最难排查的一种状态。
 *   改成异步后接口立即返回 202 + runId，客户端轮询进度。
 *
 * 为什么线程池要单独定义，不用 Spring Boot 默认的 applicationTaskExecutor：
 *   Boot 默认的池是为"通用短任务"设计的（核心 8），而且它是 @Async 的默认池。
 *   如果评测也用它，一次 3 分钟的评测会长期占用默认池的一个线程，
 *   同时别人家的 @Async（比如将来加的邮件通知）排队等这个池——
 *   两类任务的耗时差三个数量级，混在一个池里必然互相拖累。
 *   单独一个池、大小为 1，让"评测串行"成为结构性保证，而不是靠调用方自觉。
 *
 * 为什么拒绝策略用 AbortPolicy（抛 RejectedExecutionException）而不是 CallerRunsPolicy：
 *   CallerRuns 会让提交线程（也就是 HTTP 请求线程）去执行那个 3 分钟的任务，
 *   等于把异步又变回同步，而且用户看到的是请求卡住而不是一个明确的失败。
 *   Abort 会立刻抛异常，服务层翻译成 429/CONFLICT 告诉调用方"当前已有评测在排队"，
 *   这是可理解、可重试的行为。
 *
 * 为什么 setWaitForTasksToCompleteOnShutdown(true)：
 *   正常停机（发版、重启）时，让正在跑的那次尽量跑完。题目少的时候一次只要十几秒，
 *   完全来得及；真跑不完也有 awaitTerminationSeconds 兜底强杀。
 *   代价必须写清楚：被强杀的那次会永久停在 RUNNING（没有心跳/续约机制），
 *   需要人工把状态改成 FAILED。不做自动回收，是因为那要额外一套
 *   "谁在跑、跑到哪、多久没动"的判定，属于第 11 周之后的事。
 */
@Configuration
@EnableAsync
@EnableConfigurationProperties(EvaluationProperties.class)
public class EvaluationConfig {

    /** 异步评测线程池的 bean 名。@Async 要按名字指定，因为有多个 Executor 时按类型注入会歧义。 */
    public static final String EXECUTOR_BEAN = "evaluationExecutor";

    @Bean(EXECUTOR_BEAN)
    public ThreadPoolTaskExecutor evaluationExecutor(EvaluationProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.getExecutorCoreSize());
        executor.setMaxPoolSize(properties.getExecutorMaxSize());
        executor.setQueueCapacity(properties.getExecutorQueueCapacity());
        executor.setThreadNamePrefix("eval-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(120);
        executor.initialize();
        return executor;
    }
}
