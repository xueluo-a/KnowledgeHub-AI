package com.knowledgehub.conversation.config;

import com.knowledgehub.conversation.chat.ChatCompletionClient;
import com.knowledgehub.conversation.chat.SpringAiChatCompletionClient;
import io.micrometer.observation.ObservationRegistry;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.RestClient;

/**
 * 问答模型的装配。
 *
 * 三个必须显式设置、不能吃默认值的地方（每一个都能在线上造成真实故障）：
 *
 * 1) RetryTemplate：Spring AI 的 RetryUtils.DEFAULT_RETRY_TEMPLATE 是
 *    maxAttempts(10) + exponentialBackoff(2s, ×5, 上限 180s)。
 *    配上 60 秒读超时，一次上游故障最坏要等 19 分钟才返回错误——
 *    而这段时间里 Tomcat 线程、数据库连接、前端请求全都挂着。
 *    这里改成"最多 2 次、固定 1 秒间隔"，最坏等待从 19 分钟降到 2 分钟左右。
 *    （这个数字可以这样验证：javap -c -p 反编译 spring-ai-retry 的 RetryUtils，
 *    看 static 块里 maxAttempts 与 exponentialBackoff 的实参。）
 *
 * 2) RestClient 的读写超时：Spring AI 默认不设超时（走 JDK 默认，等于无限等）。
 *    模型 endpoint 半死不活（TCP 通但不返回）时，没有读超时就是永久挂起。
 *
 * 3) observationRegistry：显式 NOOP 而不是注入。本项目 V2 才做可观测性
 *    （Prometheus/Grafana 明确在范围外）。注入一个真的 registry 会顺手打开
 *    Spring AI 的 observation，产生一批没人看的 span，还多一层
 *    "actuator 没配好就启动失败"的风险。要观测时再显式换掉这一行。
 *
 * 为什么 chatModel 的返回类型写 ChatModel（接口）而不是 OpenAiChatModel：
 *   bean 的"暴露类型"决定了别人能调什么。用接口暴露，意味着
 *   SpringAiChatCompletionClient 只依赖 ChatModel 的 call()，
 *   将来把 OpenAI 换成别的（比如接一个本地推理服务）时，client 一行不用改。
 *   但构造 OpenAiChatModel 本身必须用具体类（它的 Builder 才有 retryTemplate）。
 *
 * 为什么 apiKey 为空时抛 IllegalStateException（与 embedding 的处理一致）：
 *   问答是产品的核心能力。给一个"能启动但不工作"的默认实现，会让问题延迟到
 *   用户提问时才出现，且表现为 503 而不是"配置缺失"。
 *   启动即失败是成本最低的暴露方式。
 */
@Configuration
@EnableConfigurationProperties(ChatProperties.class)
public class ChatConfig {

    private static final Logger log = LoggerFactory.getLogger(ChatConfig.class);

    private final ChatProperties properties;

    /**
     * 构造器注入而不是在 @Bean 方法上加参数，是为了让 {@link #validateRagBudget()}
     * 能作为无参方法执行——Spring 调用 @PostConstruct 时不传任何参数，
     * 写成 {@code @PostConstruct void validate(ChatProperties p)} 会被静默跳过
     * （或者在某些容器下抛 IllegalArgumentException），校验就形同不存在。
     */
    public ChatConfig(ChatProperties properties) {
        this.properties = properties;
    }

    /**
     * 启动期校验上下文预算的几个参数是否自洽。
     *
     * 为什么这类校验必须放在启动期，而不是在组装上下文时判：
     *   下面三种配置错误都是"静默失效"——系统照常工作，只是你以为生效的限制
     *   根本没生效。放到启动期，改错配置会在启动日志里立刻看到，
     *   而不是等到第 10 周评测发现"调了参数没反应"时回头排查。
     */
    @PostConstruct
    void validateRagBudget() {
        ChatProperties.Rag rag = properties.getRag();

        if (rag.getMaxContextChunks() > rag.getTopK()) {
            throw new IllegalStateException(
                    "knowledgehub.chat.rag.max-context-chunks (" + rag.getMaxContextChunks()
                            + ") must not exceed top-k (" + rag.getTopK()
                            + "): the chunk cap would never be reached, so it silently has no effect");
        }
        if (rag.getMinHits() > rag.getTopK()) {
            throw new IllegalStateException(
                    "knowledgehub.chat.rag.min-hits (" + rag.getMinHits()
                            + ") must not exceed top-k (" + rag.getTopK()
                            + "): retrieval can never satisfy the threshold, "
                            + "so every question would be refused");
        }
        if (rag.getHistoryTurns() < 0) {
            throw new IllegalStateException(
                    "knowledgehub.chat.rag.history-turns must not be negative: " + rag.getHistoryTurns());
        }
    }

    @Bean
    public ChatModel chatModel() {
        ChatProperties.Llm llm = properties.getLlm();

        String apiKey = llm.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                    "knowledgehub.chat.llm.api-key is required (set env OPENAI_API_KEY). "
                            + "RAG cannot answer without a chat model: retrieval alone returns raw chunks, "
                            + "not answers.");
        }

        // 超时设在 HTTP 客户端层，而不是靠"重试几次"来兜住慢请求。
        // SimpleClientHttpRequestFactory 是阻塞式的，与 OpenAiChatModel 的同步 call() 匹配；
        // 用带连接池的客户端在这里没有收益（问答请求量不是瓶颈，单次耗时才大）。
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(llm.getConnectTimeout());
        requestFactory.setReadTimeout(llm.getReadTimeout());

        OpenAiApi openAiApi = OpenAiApi.builder()
                .baseUrl(llm.getBaseUrl())
                .apiKey(apiKey)
                .restClientBuilder(RestClient.builder().requestFactory(requestFactory))
                .build();

        OpenAiChatOptions defaultOptions = OpenAiChatOptions.builder()
                .model(llm.getModel())
                .temperature(llm.getTemperature())
                .maxTokens(llm.getMaxTokens())
                .build();

        // retryOn 只列 TransientAiException，含义是"只有这类异常才重试"。
        // Spring AI 在解析响应时只把 429 与 5xx 包装成 TransientAiException，
        // 其余 4xx 是 NonTransientAiException（不该重试），而超时抛的是
        // ResourceAccessException（IO 异常包装）——它不在重试名单里，
        // 所以"超时"这条路径天然不重试。这正是我们要的：
        // 一个已经等了 60 秒的请求，不该再让用户等 60 秒。
        RetryTemplate retryTemplate = RetryTemplate.builder()
                .maxAttempts(llm.getMaxAttempts())
                .fixedBackoff(llm.getRetryBackoff())
                .retryOn(TransientAiException.class)
                .build();

        log.info("chat model initialized: model={}, temperature={}, maxTokens={}, "
                        + "connectTimeout={}, readTimeout={}, maxAttempts={}, retryBackoff={}",
                llm.getModel(), llm.getTemperature(), llm.getMaxTokens(),
                llm.getConnectTimeout(), llm.getReadTimeout(),
                llm.getMaxAttempts(), llm.getRetryBackoff());

        return OpenAiChatModel.builder()
                .openAiApi(openAiApi)
                .defaultOptions(defaultOptions)
                // 不做工具调用（V2 范围外），但 ToolCallingManager 是必填构造参数。
                // 给默认实现：它在"没有 tools 的请求"上什么都不做。
                .toolCallingManager(ToolCallingManager.builder().build())
                .retryTemplate(retryTemplate)
                .observationRegistry(ObservationRegistry.NOOP)
                .build();
    }

    /**
     * 模型调用的边界实现。
     *
     * 为什么把它做成 bean、而不是让 ChatService 直接 new：
     *   它需要 ChatModel 与 modelId 两个依赖，用 bean 才能按配置装配；
     *   而 ChatService 只声明依赖 ChatCompletionClient 接口，
     *   因此测试里替换成确定性实现时不需要动 ChatService 的任何一行。
     *
     * 注意这里没有 @ConditionalOnMissingBean：生产只有这一个实现。
     * 测试侧的替身由测试配置显式声明为 @Primary 覆盖（与 FixedEmbeddingProvider 同一手法），
     * 而不是让生产代码开一个"没有就用别的"的口子——那种口子在生产环境遗漏配置时
     * 会静默降级到一个不该存在的实现。
     */
    @Bean
    public ChatCompletionClient chatCompletionClient(ChatModel chatModel) {
        return new SpringAiChatCompletionClient(chatModel, properties.getLlm().getModel());
    }
}
