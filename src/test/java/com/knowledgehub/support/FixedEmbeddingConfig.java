package com.knowledgehub.support;

import com.knowledgehub.retrieval.config.RetrievalProperties;
import com.knowledgehub.retrieval.embedding.EmbeddingProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 集成测试用的向量源。
 *
 * 为什么必须在测试里替换 EmbeddingProvider：
 *   真实实现会调 OpenAI 兼容端点——按 token 计费、有速率限制、结果随模型版本漂移。
 *   用它跑测试会得到"测试结果依赖第三方服务状态"的脆弱套件，且每跑一次就在花钱。
 *   这是唯一一处"测试必须用替身"的地方，理由是它是外部付费服务，
 *   而不是"我懒得起中间件"——数据库、对象存储、检索引擎都已经换成真实容器了。
 *
 * 为什么用 @Primary 覆盖而不是把生产的 bean 拿掉：
 *   生产的 RetrievalConfig 仍然会被装配（它负责校验 apiKey 是否存在、构造 OpenAiApi），
 *   让它照常创建，再在这里用 @Primary 顶掉注入点，等于顺带验证了
 *   "生产装配路径在测试配置下不会抛异常"。
 */
@TestConfiguration
public class FixedEmbeddingConfig {

    @Bean
    @Primary
    public EmbeddingProvider fixedEmbeddingProvider(RetrievalProperties properties) {
        return new FixedEmbeddingProvider(properties.getEmbedding().getDimension());
    }
}
