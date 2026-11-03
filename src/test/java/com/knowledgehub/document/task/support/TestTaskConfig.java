package com.knowledgehub.document.task.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 第 5 周集成测试的消息发布替身装配。
 *
 * 为什么只保留消息发布器这一个替身，而把任务处理器改成用 @MockitoBean：
 *   消息发布器要断言的是"发布了哪些消息、顺序如何"，用内存实现比 Mockito 更直观，
 *   而且它不参与 Spring 的按类型分发（@Primary 可以干净地顶掉生产实现）。
 *   任务处理器从第 8 周起是"一组按 TaskType 分发的 bean"，
 *   往这个集合里再塞一个 @Primary 的桩会变成"两个处理器都声称支持 PARSE"——
 *   谁执行取决于 bean 注册顺序。这类不确定性必须在装配层就被拒绝
 *   （见 DocumentTaskProcessor.indexByType），所以需要控制处理器行为的测试
 *   改用 @MockitoBean 直接替换掉那个具体的处理器 bean。
 *
 * 为什么保留真实的 RabbitConfig 与 RabbitTaskMessagePublisher：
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
}
