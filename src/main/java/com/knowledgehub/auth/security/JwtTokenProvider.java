package com.knowledgehub.auth.security;

import com.knowledgehub.auth.entity.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

/**
 * access token 的签发与解析。
 *
 * 选 jjwt 0.12.x 而不是 auth0/java-jwt：
 *   jjwt 的 builder/parser 是流式 API，密钥类型（SecretKey）由编译器保证，
 *   用错算法会编译期报错而不是运行期才发现；java-jwt 的 API 更简洁，但算法字符串
 *   是运行期决定的，写错只能靠测试兜。两者功能等价，本项目选"错误更早暴露"的那个。
 *
 * 为什么在构造函数里校验 secret 长度：
 *   HS256 要求密钥至少 256 位，短了 jjwt 会在首次签名时抛 WeakKeyException，
 *   那时应用已经启动完成、请求已经进来，排查面变大。放在构造函数里，
 *   配错就直接启动失败——fail fast，错误发生在"能看到日志"的时刻。
 */
@Component
public class JwtTokenProvider {

    public static final String CLAIM_USERNAME = "username";
    public static final String CLAIM_ROLE = "role";

    private static final int MIN_SECRET_BYTES = 32;

    private final JwtProperties properties;
    private final SecretKey signingKey;

    public JwtTokenProvider(JwtProperties properties) {
        this.properties = properties;

        byte[] secretBytes = properties.secret() == null
                ? new byte[0]
                : properties.secret().getBytes(StandardCharsets.UTF_8);

        if (secretBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "knowledgehub.jwt.secret 至少需要 " + MIN_SECRET_BYTES
                            + " 字节（HS256 要求 256 位密钥），当前只有 "
                            + secretBytes.length + " 字节");
        }
        this.signingKey = Keys.hmacShaKeyFor(secretBytes);
    }

    /**
     * 签发访问令牌。sub 放用户 ID，用户名与角色放自定义 claim。
     *
     * 为什么把 role 放进令牌：每次请求都查库拿角色会让 JWT 失去意义。
     * 代价是"改了角色要等令牌过期才生效"，所以 access token 只给 15 分钟。
     */
    public String createAccessToken(User user) {
        Instant now = Instant.now();
        Instant expiry = now.plus(properties.accessTokenTtl());

        return Jwts.builder()
                .issuer(properties.issuer())
                .subject(String.valueOf(user.getId()))
                .claim(CLAIM_USERNAME, user.getUsername())
                .claim(CLAIM_ROLE, user.getRole())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(signingKey)
                .compact();
    }

    /**
     * 校验并解析访问令牌。
     *
     * 解析时会自动校验签名、过期时间、issuer——三者任一不符都抛 JwtException 的子类。
     * 调用方只需要区分 ExpiredJwtException（过期，提示前端去刷新）
     * 与其他 JwtException（被篡改或格式错误，直接清掉本地令牌重新登录）。
     */
    public UserPrincipal parseAccessToken(String token) throws JwtException {
        Claims claims = Jwts.parser()
                .verifyWith(signingKey)
                .requireIssuer(properties.issuer())
                .build()
                .parseSignedClaims(token)
                .getPayload();

        return new UserPrincipal(
                Long.valueOf(claims.getSubject()),
                claims.get(CLAIM_USERNAME, String.class),
                claims.get(CLAIM_ROLE, String.class));
    }

    /**
     * 访问令牌有效期（秒），返回给前端用于决定何时提前刷新。
     */
    public long accessTokenTtlSeconds() {
        return properties.accessTokenTtl().toSeconds();
    }
}
