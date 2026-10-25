package com.knowledgehub.document.task.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 第 5 周集成测试的替身装配。
 *
 * 与第 4 周的 TestStorageConfig 同理：用 @Primary 覆盖生产 bean，
 * 让调度逻辑在不连 RabbitMQ 的情况下可被断言。
 *
 * 为什么同时保留真实 RabbitConfig 与 RabbitTaskMessagePublisher：
 *   它们仍然会被创建（只是没人注入），顺带验证"拓扑声明 + 客户端构造在无 broker
 *   环境下不会失败"。如果哪天有人在 RabbitConfig 里加了启动时探活，测试会立刻变红，
 *   这正是我们想要的信号（应用启动不该依赖 broker 可用）。
 */
@TestConfiguration
public class TestTaskConfig {

    @Bean
    @Primary
    public InMemoryTaskMessagePublisher inMemoryTaskMessagePublisher() {
        return new InMemoryTaskMessagePublisher();
    }

    @Bean
    @Primary
    public StubDocumentTaskHandler stubDocumentTaskHandler() {
        return new StubDocumentTaskHandler();
    }
}
