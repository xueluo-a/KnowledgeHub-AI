package com.knowledgehub.common.idempotency;

import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.common.security.AuthenticatedUser;
import com.knowledgehub.common.web.ErrorResponseWriter;
import com.knowledgehub.common.web.WebFilterOrder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

/**
 * 幂等过滤器：同一个逻辑操作只执行一次。
 *
 * 解决的问题不是"接口重复调用会报错"，而是"重复调用会留下两份副作用"：
 *   - 双击上传 → 两条 documents 记录、两个对象存储文件、两次解析任务；
 *   - 双击发起评测 → 两次全库检索 + 两倍的模型费用；
 *   - 客户端超时自动重发 → 用户看到"提交失败"，实际上服务端已经成功，
 *     他再点一次就变成两份。
 * 这类问题的特征是"用户操作一次，系统里出现两条"，而接口本身的返回码完全正常，
 * 靠日志很难发现。
 *
 * 为什么用 Redis 的 SETNX 而不是数据库唯一索引（第 5 周那样）：
 *   幂等记录是有生命周期的临时状态，不是业务数据：
 *     1) 它必须能自动过期。落库就要写清理任务，否则一年后表里全是
 *        "三分钟前就没人关心的请求指纹"；
 *     2) 它不需要被 join、不需要被审计、不需要事务；
 *     3) 它写在每个写请求的关键路径上，用主键冲突来处理需要一次磁盘写 + 一次事务。
 *   第 5 周的 document_tasks 幂等键是另一回事：那个键要保证"同一份文件永远只处理一次"，
 *   属于业务约束，必须持久化、必须有唯一索引兜底。两个场景的取舍方向不同。
 *   代价：Redis 重启（未开 AOF）会丢幂等状态，极端情况下重复请求会漏挡；
 *   对"防双击"这个目标来说可以接受——第 5 周的持久化幂等键仍然守着真正的业务底线。
 *
 * 为什么记录要在"服务端失败"时删掉：
 *   幂等记录的含义是"这个请求已经被受理"。如果第一次请求以 500 结束，
 *   它其实没有完成，而记录还留着——用户重试会拿到 409，
 *   等于用一次服务端故障把他永久锁住 24 小时。这是幂等实现里最常见的坑，
 *   而且只在"出过错之后"才暴露。
 *   判据用 HTTP 状态码 < 500 而不是"有没有抛异常"：
 *   业务校验失败（400/404/409）是确定的结论，重试同样的请求还是同样结果，
 *   让记录保留反而能省掉一次重复计算。
 */
@Component
@Order(WebFilterOrder.IDEMPOTENCY)
public class IdempotencyFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyFilter.class);

    /** 记录里存的值：请求体摘要，用于区分"正常重放"与"复用了 key 换 payload"。 */
    private static final String NO_PAYLOAD = "-";

    private final StringRedisTemplate redisTemplate;
    private final IdempotencyKeyFactory keyFactory;
    private final IdempotencyProperties properties;
    private final ErrorResponseWriter errorResponseWriter;

    public IdempotencyFilter(
            StringRedisTemplate redisTemplate,
            IdempotencyKeyFactory keyFactory,
            IdempotencyProperties properties,
            ErrorResponseWriter errorResponseWriter) {
        this.redisTemplate = redisTemplate;
        this.keyFactory = keyFactory;
        this.properties = properties;
        this.errorResponseWriter = errorResponseWriter;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        if (!keyFactory.shouldProtect(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        Long userId = currentUserId();
        byte[] body = readBodyIfSafe(request);

        // 包装请求：body 已经被我们读走，不包一层的话控制器会读到空流。
        HttpServletRequest effective =
                body == null ? request : new CachedBodyRequestWrapper(request, body);

        Optional<IdempotencyKey> keyOpt = keyFactory.resolve(effective, userId, body);
        if (keyOpt.isEmpty()) {
            filterChain.doFilter(effective, response);
            return;
        }
        IdempotencyKey key = keyOpt.get();

        Boolean acquired = tryAcquire(key);
        if (acquired == null) {
            // Redis 不可用：放行。理由与缓存 fail-open 相同——
            // 幂等是"减少重复"的优化项，不是"允许被处理"的前提条件。
            // 反过来（Redis 挂了就拒绝所有写请求）等于让 Redis 的可用性
            // 决定整个系统的可用性，而写请求才是这个产品的主功能。
            filterChain.doFilter(effective, response);
            return;
        }
        if (!acquired) {
            onDuplicate(key, userId);
            errorResponseWriter.write(
                    response, ErrorCode.IDEMPOTENCY_CONFLICT, retryAfterSeconds(key.ttl()));
            return;
        }

        boolean completed = false;
        try {
            filterChain.doFilter(effective, response);
            completed = response.getStatus() < 500;
        } finally {
            if (!completed) {
                release(key);
            }
        }
    }

    /**
     * 申请执行权。
     *
     * @return TRUE 抢到；FALSE 已被占用；null 表示 Redis 不可用（调用方放行）
     */
    private Boolean tryAcquire(IdempotencyKey key) {
        String value = key.payloadDigest().isEmpty() ? NO_PAYLOAD : key.payloadDigest();
        try {
            // setIfAbsent + 过期时间在一条命令里下发（SET key value NX PX ttl），
            // 不是"先 setIfAbsent 再 expire"两步。
            // 两步写法有个经典事故：第一次 SETNX 成功、进程在 EXPIRE 之前挂掉，
            // 这个 key 就永远不过期——该用户此后所有同名请求都会被 409 挡住，
            // 而且没有人会想到去看 Redis 里有没有一个没有 TTL 的 key。
            Boolean result = redisTemplate.opsForValue().setIfAbsent(key.value(), value, key.ttl());
            return Boolean.TRUE.equals(result);
        } catch (DataAccessException e) {
            log.warn("idempotency check failed, request passes through: key={}, reason={}",
                    key.value(), e.toString());
            return null;
        }
    }

    private void release(IdempotencyKey key) {
        try {
            redisTemplate.delete(key.value());
        } catch (DataAccessException e) {
            // 删不掉就让 TTL 兜底：最坏结果是用户在这段时间内重试会被 409 拦住。
            // 这条日志是唯一能解释"为什么我重试一直被拒"的线索。
            log.warn("failed to release idempotency key, ttl will take effect: key={}, reason={}",
                    key.value(), e.toString());
        }
    }

    private void onDuplicate(IdempotencyKey key, Long userId) {
        String existing = safeGet(key);
        if (!NO_PAYLOAD.equals(existing) && !existing.isEmpty()
                && !existing.equals(key.payloadDigest())) {
            // 同一个 key 配了不同的 body：这是客户端的用法错误（应每个操作一个新 key），
            // 不是正常的网络重试。日志里单独标出来，否则排查时会误判成"幂等太严"。
            log.warn("idempotency key reused with a different payload: key={}, userId={}",
                    key.value(), userId);
        } else {
            log.info("duplicate request rejected: source={}, key={}, userId={}",
                    key.source(), key.value(), userId);
        }
    }

    private String safeGet(IdempotencyKey key) {
        try {
            String value = redisTemplate.opsForValue().get(key.value());
            return value == null ? "" : value;
        } catch (DataAccessException e) {
            return "";
        }
    }

    /**
     * 只有"长度已知且不大、且不是文件上传"时才读 body。
     *
     * 三条限制各自的理由：
     *   multipart —— 20MB 的文件整体进堆内存，几个并发就 OOM，且读完之后
     *                容器还得再解析一遍 multipart，等于读了两遍；
     *   length<=0 —— chunked 传输没有预知长度，读之前无法确认不会超限；
     *   length>max —— 同 multipart。
     * 三种情况都只影响"自动去重"，带 Idempotency-Key 头的请求仍然生效
     * （header 模式的 key 不需要 body），所以文件上传的幂等没有被削弱。
     */
    private byte[] readBodyIfSafe(HttpServletRequest request) {
        String contentType = request.getContentType();
        if (contentType != null
                && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/")) {
            return null;
        }
        long length = request.getContentLengthLong();
        if (length <= 0 || length > properties.getMaxBodyBytes()) {
            return null;
        }
        try {
            return request.getInputStream().readAllBytes();
        } catch (IOException e) {
            // 读失败时输入流已经被部分消费，下游大概率也会失败。
            // 这里不吞掉请求，让它继续往下走，由真正的读取方报错——
            // 那时的堆栈指向真实原因，比在这里抛一个包装过的 IOException 更好排查。
            log.warn("failed to read request body for idempotency, skip dedupe: uri={}, reason={}",
                    request.getRequestURI(), e.toString());
            return null;
        }
    }

    private Long currentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return null;
        }
        Object principal = authentication.getPrincipal();
        if (principal instanceof AuthenticatedUser user) {
            return user.id();
        }
        return null;
    }

    /**
     * Retry-After 用秒。
     *
     * 5 秒的自动窗口取整会变成 5，24 小时的 header 窗口会变成 86400 ——
     * 后者看起来荒谬，但它诚实：客户端确实要等这么久，除非换一个新的 key。
     * 前端把它当成"这条记录的有效期"来用，比给一个乐观的短数字更有指导意义。
     */
    private static long retryAfterSeconds(Duration ttl) {
        return Math.max(1L, ttl.toSeconds());
    }
}
