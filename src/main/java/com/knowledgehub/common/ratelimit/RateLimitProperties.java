package com.knowledgehub.common.ratelimit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.ArrayList;
import java.util.List;

/**
 * 限流参数（knowledgehub.rate-limit.*）。
 *
 * 为什么一定要有 defaultRule：
 *   漏配一条规则在新增接口时是常态，而漏配的表现是"这个接口完全不限流"——
 *   它不会报错、不会告警，只会在被刷爆的时候才被发现。
 *   有兜底规则之后，"漏配"退化成"用更宽松的通用额度"，是一条已知的降级路径，
 *   而不是一个隐藏的洞。
 *
 * 为什么规则用列表而不是 Map（key 是接口名）：
 *   列表的匹配顺序是有意义的（先配的先匹配），而 YAML 里的 Map 顺序依赖实现、
 *   不保证稳定。路径可以重叠（比如「按知识库上传文档」同时命中「知识库下任意路径」），
 *   顺序必须可控。
 *   注意 javadoc 里不能直接写带星号的路径通配（星号紧跟斜杠会提前闭合注释块），
 *   所以这里的例子用中文描述，具体模式见 application.yml。
 */
@Validated
@ConfigurationProperties(prefix = "knowledgehub.rate-limit")
public class RateLimitProperties {

    /**
     * 总开关。
     *
     * 压测时需要能关掉：第 11 周的压测要测"接口本身能扛多少并发"，
     * 如果限流开着，超过容量的请求会被 429，测出来的就不是系统容量而是限流阈值。
     * 所以压测的操作顺序是"先关限流测容量，再开限流验保护"。
     */
    private boolean enabled = true;

    @Valid
    private List<RateLimitRule> rules = new ArrayList<>();

    @Valid
    @NotNull
    private RateLimitRule defaultRule = new RateLimitRule();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<RateLimitRule> getRules() {
        return rules;
    }

    public void setRules(List<RateLimitRule> rules) {
        this.rules = rules;
    }

    public RateLimitRule getDefaultRule() {
        return defaultRule;
    }

    public void setDefaultRule(RateLimitRule defaultRule) {
        this.defaultRule = defaultRule;
    }
}
