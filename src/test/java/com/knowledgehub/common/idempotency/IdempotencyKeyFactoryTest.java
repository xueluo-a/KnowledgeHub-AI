package com.knowledgehub.common.idempotency;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 幂等键构造的单元测试：不碰 Redis、不碰 Spring 容器。
 *
 * 这里验证的全部是"同一个逻辑操作是否得到同一个 key"这个纯函数性质。
 * 它是幂等能否生效的前提：key 算错了，Redis 里的 SETNX 再正确也没有意义。
 * 真正的"重复请求被拦"由 AdmissionControlIntegrationTest 端到端验证。
 */
class IdempotencyKeyFactoryTest {

    private static final String PATH = "/api/v1/kbs/7/documents";

    private IdempotencyKeyFactory factory;

    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        IdempotencyProperties properties = new IdempotencyProperties();
        properties.setEnabled(true);
        properties.setTtl(Duration.ofHours(24));
        properties.setAutoWindow(Duration.ofSeconds(5));
        properties.setMaxBodyBytes(1024);
        properties.setPaths(List.of("/api/v1/kbs/*/documents"));

        factory = new IdempotencyKeyFactory(properties);
        request = new MockHttpServletRequest("POST", PATH);
    }

    @Test
    @DisplayName("带合法 Idempotency-Key：用它构造 key，TTL 取长窗口")
    void headerModeUsesHeaderAndLongTtl() {
        request.addHeader(IdempotencyKeyFactory.HEADER_NAME, "order-2026-0001");

        Optional<IdempotencyKey> key = factory.resolve(request, 42L, "{}".getBytes(StandardCharsets.UTF_8));

        assertThat(key).isPresent();
        assertThat(key.get().source()).isEqualTo(IdempotencyKey.SOURCE_HEADER);
        assertThat(key.get().value()).isEqualTo("kh:idem:key:42:order-2026-0001");
        // 24 小时：客户端声明了"这是同一个操作的重试"，隔天重试也应当被认出来
        assertThat(key.get().ttl()).isEqualTo(Duration.ofHours(24));
    }

    @Test
    @DisplayName("没带头：同一 body 两次得到同一个 key，TTL 取短窗口")
    void autoModeIsStableForSameBody() {
        byte[] body = "{\"name\":\"制度库\"}".getBytes(StandardCharsets.UTF_8);

        String first = factory.resolve(request, 42L, body).orElseThrow().value();

        MockHttpServletRequest second = new MockHttpServletRequest("POST", PATH);
        String again = factory.resolve(second, 42L, body).orElseThrow().value();

        assertThat(first).isEqualTo(again);
        // 5 秒窗口：防双击，但不会拦住"用户真的想再传一遍"
        assertThat(factory.resolve(request, 42L, body).orElseThrow().ttl())
                .isEqualTo(Duration.ofSeconds(5));
    }

    @Test
    @DisplayName("body 不同：key 必须不同，否则两次不同的上传会被判成重复")
    void autoModeDiffersForDifferentBody() {
        String a = factory.resolve(request, 42L, "{\"name\":\"A\"}".getBytes(StandardCharsets.UTF_8))
                .orElseThrow().value();
        String b = factory.resolve(request, 42L, "{\"name\":\"B\"}".getBytes(StandardCharsets.UTF_8))
                .orElseThrow().value();

        assertThat(a).isNotEqualTo(b);
    }

    @Test
    @DisplayName("路径不同：key 必须不同（同样是空 body 也不能撞）")
    void autoModeDiffersForDifferentPath() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        String onPath7 = factory.resolve(
                new MockHttpServletRequest("POST", "/api/v1/kbs/7/documents"), 42L, body)
                .orElseThrow().value();
        String onPath8 = factory.resolve(
                new MockHttpServletRequest("POST", "/api/v1/kbs/8/documents"), 42L, body)
                .orElseThrow().value();

        assertThat(onPath7).isNotEqualTo(onPath8);
    }

    @Test
    @DisplayName("用户不同：key 必须不同，否则 A 的提交会拦住 B 的同一份提交")
    void autoModeDiffersForDifferentUser() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        String user42 = factory.resolve(request, 42L, body).orElseThrow().value();
        String user43 = factory.resolve(request, 43L, body).orElseThrow().value();

        assertThat(user42).isNotEqualTo(user43);
    }

    @Test
    @DisplayName("header 含非法字符（冒号/超长）：降级为自动窗口，不抛异常也不 400")
    void illegalHeaderFallsBackToAutoMode() {
        request.addHeader(IdempotencyKeyFactory.HEADER_NAME, "a:42:hijack");

        Optional<IdempotencyKey> key = factory.resolve(
                request, 42L, "{}".getBytes(StandardCharsets.UTF_8));

        assertThat(key).isPresent();
        assertThat(key.get().source()).isEqualTo(IdempotencyKey.SOURCE_AUTO);
        assertThat(key.get().value()).doesNotContain("hijack");
    }

    @Test
    @DisplayName("拿不到 userId：放弃幂等（宁可漏挡，也不要跨用户误挡）")
    void missingUserGivesEmpty() {
        request.addHeader(IdempotencyKeyFactory.HEADER_NAME, "order-2026-0001");

        assertThat(factory.resolve(request, null, "{}".getBytes(StandardCharsets.UTF_8)))
                .isEmpty();
    }

    @Test
    @DisplayName("没有 body（multipart 或超限）：自动去重放弃，header 模式仍然生效")
    void noBodySkipsAutoButKeepsHeader() {
        assertThat(factory.resolve(request, 42L, null)).isEmpty();

        request.addHeader(IdempotencyKeyFactory.HEADER_NAME, "order-2026-0001");
        assertThat(factory.resolve(request, 42L, null)).isPresent();
    }

    @Test
    @DisplayName("GET 永远不拦：天然幂等，拦它只会给前端添麻烦")
    void getIsNeverProtected() {
        MockHttpServletRequest get = new MockHttpServletRequest("GET", PATH);
        assertThat(factory.shouldProtect(get)).isFalse();
    }

    @Test
    @DisplayName("OPTIONS 不拦：跨域预检被 409 会让前端随机连不上")
    void optionsIsNeverProtected() {
        MockHttpServletRequest options = new MockHttpServletRequest("OPTIONS", PATH);
        assertThat(factory.shouldProtect(options)).isFalse();
    }

    @Test
    @DisplayName("未配置的路径不拦")
    void unmatchedPathIsNotProtected() {
        MockHttpServletRequest other = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        assertThat(factory.shouldProtect(other)).isFalse();
        assertThat(factory.shouldProtect(request)).isTrue();
    }
}
