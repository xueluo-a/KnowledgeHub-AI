package com.knowledgehub.knowledge.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 知识库模块的配置装载入口。
 *
 * 为什么需要这么薄的一个类：Spring Boot 的 @ConfigurationProperties 类只是普通 POJO，
 * 必须有人用 @EnableConfigurationProperties 把它注册成 bean（或者在它上面加 @Component，
 * 但那样会让配置类被组件扫描捡走，职责变成"数据类兼任 bean"，语义上更模糊）。
 * 单独放一个 @Configuration 的好处是"哪些配置前缀被这个模块接管"一目了然，
 * 与 conversation/config/ChatConfig、retrieval/config/RetrievalConfig 保持同一种写法。
 */
@Configuration
@EnableConfigurationProperties(KbCacheProperties.class)
public class KnowledgeCacheConfig {
}
