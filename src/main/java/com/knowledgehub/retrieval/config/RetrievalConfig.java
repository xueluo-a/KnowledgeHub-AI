package com.knowledgehub.retrieval.config;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.knowledgehub.retrieval.embedding.EmbeddingProvider;
import com.knowledgehub.retrieval.embedding.SpringAiEmbeddingProvider;
import com.knowledgehub.retrieval.index.ChunkIndexStore;
import com.knowledgehub.retrieval.index.es.ChunkIndexInitializer;
import com.knowledgehub.retrieval.index.es.ElasticsearchChunkIndexStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 检索模块的装配中心。
 *
 * 第 8 周删掉了两组 @ConditionalOnProperty（memory / local），装配只剩一条路径。
 * 原来的写法理由是"测试可以在同一个上下文里替换单个实现"，代价是生产环境多了一组
 * 永远不会被走到的分支——它们不参与任何真实流量，却要被维护、要跟着接口一起改。
 * 现在测试用 Testcontainers 起真实 ES，不再需要这些分支。
 *
 * 为什么 apiKey 缺失时要抛 IllegalStateException 而不是给一个默认实现：
 *   向量是检索质量的地基。给个"假向量"能让应用启动、能让接口返回 200，
 *   但语义检索完全不工作，而这种"静默失效"往往要等到第 10 周评测才会被发现。
 *   启动即失败是成本最低的暴露方式。
 */
@Configuration
@EnableConfigurationProperties(RetrievalProperties.class)
public class RetrievalConfig {

    private static final Logger log = LoggerFactory.getLogger(RetrievalConfig.class);

    @Bean
    public EmbeddingProvider embeddingProvider(RetrievalProperties properties) {
        String apiKey = properties.getEmbedding().getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                    "knowledgehub.retrieval.embedding.api-key is required "
                            + "(set env OPENAI_API_KEY). Embedding is mandatory since week 8: "
                            + "keyword-only retrieval cannot be fused with vector retrieval.");
        }

        OpenAiApi openAiApi = OpenAiApi.builder()
                .baseUrl(properties.getEmbedding().getBaseUrl())
                .apiKey(apiKey)
                .build();

        OpenAiEmbeddingOptions options = OpenAiEmbeddingOptions.builder()
                .model(properties.getEmbedding().getModel())
                .build();

        // MetadataMode.EMBED：只把 Document 的正文送去向量化，不拼 metadata。
        // 本项目直接调 embed(String)，不经过 Document 包装，所以这个参数实际不生效，
        // 但构造器要求它，且语义上选 EMBED 最贴切（ALL 会把 metadata 也拼进文本）。
        EmbeddingModel model = new OpenAiEmbeddingModel(openAiApi, MetadataMode.EMBED, options);

        log.info("embedding provider = openai, model={}, dims={}",
                properties.getEmbedding().getModel(),
                properties.getEmbedding().getDimension());
        return new SpringAiEmbeddingProvider(model, properties);
    }

    @Bean
    public ChunkIndexStore chunkIndexStore(
            ElasticsearchClient client,
            RetrievalProperties properties) {
        return new ElasticsearchChunkIndexStore(client, properties);
    }

    /**
     * 建索引 mapping。返回具体类型而不是 ApplicationRunner：
     * 返回具体类型便于测试按类型注入/断言；Boot 只要求 bean 实现 ApplicationRunner，
     * 与声明类型无关。
     */
    @Bean
    public ChunkIndexInitializer chunkIndexInitializer(
            ElasticsearchClient client,
            RetrievalProperties properties) {
        return new ChunkIndexInitializer(client, properties);
    }
}
