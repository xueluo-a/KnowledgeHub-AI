package com.knowledgehub.document.config;

import com.knowledgehub.document.parsing.ChunkingProperties;
import com.knowledgehub.document.task.config.TaskProperties;
import com.knowledgehub.document.upload.UploadProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 文档模块的配置装配。
 *
 * 为什么不给 UploadProperties / TaskProperties / ChunkingProperties 直接加 @Component：
 *   配置类上加 @Component 会让它变成普通 Bean，且无法用 @Validated 触发
 *   JSR-303 校验（缺 endpoint、负数配额这类错误会在启动时静默通过）。
 *   @EnableConfigurationProperties 是 Spring Boot 的正式入口：
 *   它同时完成"注册 Bean"与"绑定 + 校验"两件事，绑定失败直接启动报错。
 *   项目里 JwtProperties 也是同一套做法（见 SecurityConfig），保持一致。
 *
 * @EnableScheduling 为什么放在这里：
 *   第 5 周的重试扫描器 RetryableTaskScanner 用 @Scheduled 定时触发，
 *   @Scheduled 只有在某个 @Configuration 上声明 @EnableScheduling 才会生效。
 *   文档模块自己启用调度，比放在全局启动类上更内聚——别的模块不需要为它买单。
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties({UploadProperties.class, TaskProperties.class, ChunkingProperties.class})
public class DocumentConfig {
}
