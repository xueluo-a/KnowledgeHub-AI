package com.knowledgehub.common.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则匹配的单元测试。
 *
 * 它守的是"限流配置有没有真的作用到预期接口上"这件事——
 * 限流代码写得再对，如果规则匹配不上，线上表现就是"完全不限流"，
 * 而这种失效没有任何报错。
 */
class RateLimitRuleMatcherTest {

    private RateLimitRuleMatcher matcher;

    @BeforeEach
    void setUp() {
        RateLimitProperties properties = new RateLimitProperties();
        properties.setEnabled(true);

        RateLimitRule chat = new RateLimitRule();
        chat.setName("chat");
        chat.setMethods(List.of("POST"));
        chat.setPaths(List.of("/api/v1/conversations/*/messages"));
        chat.setScope(RateLimitScope.USER);
        chat.setCapacity(5);
        chat.setRefillPerSecond(0.1);

        RateLimitRule auth = new RateLimitRule();
        auth.setName("auth");
        auth.setMethods(List.of("POST"));
        auth.setPaths(List.of("/api/v1/auth/login", "/api/v1/auth/register"));
        auth.setScope(RateLimitScope.IP);
        auth.setCapacity(10);
        auth.setRefillPerSecond(0.2);

        RateLimitRule fallback = new RateLimitRule();
        fallback.setName("default");
        fallback.setScope(RateLimitScope.USER);
        fallback.setCapacity(60);
        fallback.setRefillPerSecond(2);

        properties.setRules(List.of(chat, auth));
        properties.setDefaultRule(fallback);

        matcher = new RateLimitRuleMatcher(properties);
    }

    @Test
    @DisplayName("单层通配：/conversations/{id}/messages 命中问答规则")
    void matchesSingleSegmentWildcard() {
        RateLimitRule rule = matcher.resolve(
                new MockHttpServletRequest("POST", "/api/v1/conversations/42/messages"));

        assertThat(rule.getName()).isEqualTo("chat");
        assertThat(rule.getCapacity()).isEqualTo(5);
        assertThat(rule.getScope()).isEqualTo(RateLimitScope.USER);
    }

    @Test
    @DisplayName("单层通配不能跨层：/conversations/42/messages/1 不该命中问答规则")
    void singleSegmentWildcardDoesNotCrossSlash() {
        RateLimitRule rule = matcher.resolve(
                new MockHttpServletRequest("POST", "/api/v1/conversations/42/messages/1"));

        assertThat(rule.getName()).isEqualTo("default");
    }

    @Test
    @DisplayName("方法不匹配：GET /auth/login 落到兜底规则（登录只有 POST）")
    void methodMismatchFallsBack() {
        RateLimitRule rule = matcher.resolve(
                new MockHttpServletRequest("GET", "/api/v1/auth/login"));

        assertThat(rule.getName()).isEqualTo("default");
    }

    @Test
    @DisplayName("登录按 IP 分桶，问答按用户分桶——两者的维度不能混")
    void scopesArePerRule() {
        assertThat(matcher.resolve(
                new MockHttpServletRequest("POST", "/api/v1/auth/login")).getScope())
                .isEqualTo(RateLimitScope.IP);
        assertThat(matcher.resolve(
                new MockHttpServletRequest("POST", "/api/v1/conversations/1/messages")).getScope())
                .isEqualTo(RateLimitScope.USER);
    }

    @Test
    @DisplayName("未配置的接口用兜底规则，而不是不限流")
    void unknownPathUsesDefaultRule() {
        RateLimitRule rule = matcher.resolve(
                new MockHttpServletRequest("GET", "/api/v1/kbs/7"));

        assertThat(rule.getName()).isEqualTo("default");
    }

    @Test
    @DisplayName("规则按配置顺序优先：写在前面的具体规则先命中")
    void firstMatchingRuleWins() {
        RateLimitProperties properties = new RateLimitProperties();
        RateLimitRule broad = new RateLimitRule();
        broad.setName("broad");
        broad.setPaths(List.of("/api/v1/kbs/**"));
        broad.setCapacity(60);

        RateLimitRule narrow = new RateLimitRule();
        narrow.setName("narrow");
        narrow.setPaths(List.of("/api/v1/kbs/*/documents"));
        narrow.setCapacity(10);

        // 宽泛的写在前面：具体路径被它吃掉，这正是"顺序有意义"要暴露的问题
        properties.setRules(List.of(broad, narrow));
        properties.setDefaultRule(new RateLimitRule());

        RateLimitRuleMatcher ordered = new RateLimitRuleMatcher(properties);
        assertThat(ordered.resolve(
                new MockHttpServletRequest("POST", "/api/v1/kbs/7/documents")).getName())
                .isEqualTo("broad");
    }
}
