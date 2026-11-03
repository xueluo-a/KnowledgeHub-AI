package com.knowledgehub.common.idempotency;

import com.knowledgehub.common.redis.RedisKeys;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 把一次请求翻译成幂等 key。
 *
 * 两种来源，对应两种语义：
 *
 * 1) 客户端带了 Idempotency-Key 头 —— 优先。
 *    语义是"我这是同一个逻辑操作的第 N 次尝试"，因此 TTL 用长窗口（配置的 24h）。
 *    这是 Stripe / 支付宝一类支付接口的通行做法：客户端生成一个 UUID，
 *    网络超时后拿同一个 UUID 重发，服务端保证只执行一次。
 *
 * 2) 没带头 —— 服务端按 (userId, method, path, body 摘要) 生成，TTL 用短窗口（5s）。
 *    语义是"这么短时间内一模一样的请求，大概是双击或代理重发"。
 *    为什么不统一用长 TTL：那会拦住"用户真的想把同一个问题再问一遍"，
 *    而这种需求在问答场景里是真实存在的（比如他觉得刚才的回答没看懂）。
 *
 * 为什么 header 要做字符集校验：
 *   Idempotency-Key 是不可信输入，它会被拼进 Redis key。
 *   不校验的话，一个形如 "a:7:b" 的值可以让 attacker 命中别人的 key
 *   （伪造/覆盖他人的幂等状态），超长值还能把 Redis 内存打爆。
 *   限定 [A-Za-z0-9_-] 且 8~128 位，既排除分隔符与空白，也保证人能读。
 *
 * 为什么没有 userId 时直接放弃幂等（返回 empty）：
 *   幂等必须"按主体隔离"。缺少 userId 时只能用客户端给的值，
 *   而两个不同用户拿到同一个 UUID 的概率虽低，一旦发生就是
 *   "A 提交成功，B 的同一请求被当成重复而 409"。
 *   宁可不做，也不要做出跨用户的错误拒绝。当前受保护的路径全部要求认证，
 *   正常不会走到这个分支。
 */
@Component
public class IdempotencyKeyFactory {

    /** 幂等键头的标准名。 */
    public static final String HEADER_NAME = "Idempotency-Key";

    /** 允许的字符集与长度。见类注释。 */
    private static final Pattern HEADER_VALUE_PATTERN = Pattern.compile("[A-Za-z0-9_-]{8,128}");

    private static final Logger log = LoggerFactory.getLogger(IdempotencyKeyFactory.class);

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    private final IdempotencyProperties properties;

    public IdempotencyKeyFactory(IdempotencyProperties properties) {
        this.properties = properties;
    }

    /**
     * 该请求是否落在需要幂等保护的范围内。
     *
     * 只拦写方法：GET/HEAD/OPTIONS 天然幂等，拦它们除了给前端添麻烦没有任何收益。
     * OPTIONS 尤其不能拦——它是浏览器的跨域预检，被 409 会让整个前端"随机连不上"。
     */
    public boolean shouldProtect(HttpServletRequest request) {
        if (!properties.isEnabled()) {
            return false;
        }
        String method = request.getMethod().toUpperCase(Locale.ROOT);
        if (!isMutating(method)) {
            return false;
        }
        String path = request.getRequestURI();
        List<String> patterns = properties.getPaths();
        if (patterns == null || patterns.isEmpty()) {
            return false;
        }
        for (String pattern : patterns) {
            if (pathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param userId 当前登录用户，null 表示拿不到（此时放弃幂等）
     * @param body   已读出的请求体，null 表示没有读（GET、multipart、或超过上限）
     */
    public Optional<IdempotencyKey> resolve(
            HttpServletRequest request, Long userId, byte[] body) {

        if (userId == null) {
            return Optional.empty();
        }

        String header = request.getHeader(HEADER_NAME);
        if (header != null && !header.isBlank()) {
            String trimmed = header.trim();
            if (HEADER_VALUE_PATTERN.matcher(trimmed).matches()) {
                return Optional.of(new IdempotencyKey(
                        RedisKeys.idempotency("key", userId + ":" + trimmed),
                        properties.getTtl(),
                        IdempotencyKey.SOURCE_HEADER,
                        body == null ? "" : sha256Hex(body)));
            }
            // 格式不合法时不让请求失败，而是降级为"按自动窗口去重"：
            // 一个前端把 key 写成带花括号的形式，不该导致它所有提交都 400。
            // 但这条 warn 必须留下来，否则"幂等为什么没生效"永远查不出原因。
            log.warn("invalid {} header, fallback to auto window: userId={}, length={}",
                    HEADER_NAME, userId, trimmed.length());
        }

        return autoKey(request, userId, body);
    }

    private Optional<IdempotencyKey> autoKey(
            HttpServletRequest request, Long userId, byte[] body) {

        // 没有 body 就无法表达"同一个请求"：同一 (user, method, path) 的两次调用
        // 可能是删两个不同的资源、也可能是重复提交，服务端无从区分。
        // 此时放弃自动去重，让请求正常通过——宁可漏挡一次双击，也不要错杀正常操作。
        if (body == null) {
            return Optional.empty();
        }

        String method = request.getMethod().toUpperCase(Locale.ROOT);
        String digest = sha256Hex(body);
        // 把 method / path / body / userId 一起摘要成一个定长串：
        //   method 必须进 key，否则 POST 与 PUT 打到同一路径、body 又恰好相同时会互相顶掉；
        //   userId 必须进 key，否则不同用户的重发会被判成彼此的重复；
        //   摘要而不是原文，是为了让 key 长度恒定（路径长短不再影响 key）。
        String fingerprint = userId + "\u0000" + method + "\u0000"
                + request.getRequestURI() + "\u0000" + digest;
        String identity = userId + ":" + sha256Hex(fingerprint.getBytes(StandardCharsets.UTF_8));

        return Optional.of(new IdempotencyKey(
                RedisKeys.idempotency("auto", identity),
                properties.getAutoWindow(),
                IdempotencyKey.SOURCE_AUTO,
                digest));
    }

    public static boolean isMutating(String method) {
        return "POST".equals(method) || "PUT".equals(method)
                || "PATCH".equals(method) || "DELETE".equals(method);
    }

    /**
     * SHA-256 十六进制摘要。
     *
     * 为什么用 SHA-256 而不是 String#hashCode：
     *   hashCode 只有 32 位，几万个请求就可能撞一次；撞了的后果是
     *   "两个不同请求被判定为重复，其中一个被 409 拦掉"——用户看到的是莫名其妙的失败。
     *   这里只需要抗碰撞，不需要抗暴力破解，所以不必加盐。
     */
    public static String sha256Hex(byte[] input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(input);
            StringBuilder sb = new StringBuilder(hashed.length * 2);
            for (byte b : hashed) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 规范强制实现的算法，拿不到只可能是运行环境被裁剪过。
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
