package com.knowledgehub.auth.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * JWT 配置项，绑定 application.yml 里的 knowledgehub.jwt.*。
 *
 * 用 record 而不是带 setter 的类：这些值启动后不允许再变，
 * record 天然不可变，构造即校验，避免运行期被反射改掉。
 *
 * 用 Duration 而不是 long 秒数：yml 里写 PT15M / P7D 是自解释的，
 * 写 900 就要靠注释才看得懂；Spring 自带 Duration 转换器，不需要额外代码。
 *
 * @param issuer        签发者，解析时会校验，防止别的系统用同一密钥签的令牌混进来
 * @param secret        HS256 密钥，至少 32 字节（256 位），生产环境用环境变量覆盖
 * @param accessTokenTtl  访问令牌有效期，短期、不落库
 * @param refreshTokenTtl 刷新令牌有效期，长期、落库可撤销
 */

@ConfigurationProperties(prefix = "knowledgehub.jwt")
public record JwtProperties(
        String issuer,
        String secret,
        Duration accessTokenTtl,
        Duration refreshTokenTtl) {
}
