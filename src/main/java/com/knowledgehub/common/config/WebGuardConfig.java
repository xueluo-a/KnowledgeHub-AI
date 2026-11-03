package com.knowledgehub.common.config;

import com.knowledgehub.common.idempotency.IdempotencyProperties;
import com.knowledgehub.common.ratelimit.RateLimitProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 准入控制（限流 + 幂等）的配置装载入口。
 *
 * 为什么两个前缀放在同一个类里：
 *   它们是同一层的两件事——都发生在"业务代码之前"、都写 Redis、都以
 *   Filter 形式挂在安全链之后。配置放在一起，看代码的人一眼能知道
 *   "这个系统在入口处做了哪两道检查"。分成两个类也行，但那样
 *   "入口处一共几道闸"就要靠翻包结构来回答。
 *
 * 为什么不用 @Component + @ConfigurationProperties 直接标在属性类上：
 *   那样属性类会被组件扫描捡走，一个纯数据类顺便承担了 bean 定义职责，
 *   而且扫描范围一变（比如 @SpringBootApplication 的 basePackages 调整）
 *   配置就静默失效。显式的 @EnableConfigurationProperties 让"谁注册了它"可查。
 */
@Configuration
@EnableConfigurationProperties({IdempotencyProperties.class, RateLimitProperties.class})
public class WebGuardConfig {
}
