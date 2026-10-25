package com.knowledgehub.document.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 集成测试用的存储替换。
 *
 * 为什么用 @Primary 覆盖而不是 @MockitoBean：
 *   集成测试要断言"上传完成后对象真的在存储里、key 长什么样、字节对不对"，
 *   这需要真实实现的行为，不是一个只会记录调用的 mock。
 *
 * 为什么保留真实的 StorageConfig：
 *   这样 MinioClient 仍然会被创建（只是没人调用），
 *   顺带验证了"配置绑定 + 客户端构造在无 MinIO 环境下不会失败"——
 *   如果哪天有人在 StorageConfig 里加了启动时探活，这个测试会立刻变红，
 *   而那正是我们想要的信号（应用启动不该依赖存储可用）。
 */
@TestConfiguration
public class TestStorageConfig {

    @Bean
    @Primary
    public InMemoryObjectStorage inMemoryObjectStorage() {
        return new InMemoryObjectStorage();
    }
}
