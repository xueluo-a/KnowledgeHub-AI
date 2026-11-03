package com.knowledgehub.common.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

import java.util.List;
import java.util.Locale;

/**
 * 为一次请求选出适用的限流规则。
 *
 * 为什么匹配结果要允许"没命中任何规则"而不是抛异常：
 *   接口在持续增加（第 11 周之后还有 DDL 清理、可能的新接口），
 *   每次新增接口都得记得回来配规则不现实。匹配不到就用兜底规则，
 *   让系统有一个"始终有一个宽松上限"的行为，而不是"这个接口裸奔"。
 *
 * 为什么先比路径再比方法、且路径顺序决定优先级：
 *   更具体的路径必须写在更宽泛的前面。比如「按会话提问」与「会话下任意路径」，
 *   后者会把前者的请求也匹配走。如果把宽泛的写在前面，
 *   问答接口永远拿不到自己那条更紧的规则。
 *   这是 Ant 风格匹配器的通病，靠"配置顺序有意义"解决，而不是靠最长匹配算法——
 *   最长匹配在"两条规则长度相同但语义不同"时同样会给出意外结果，
 *   不如让配置顺序显式表达意图。
 *   （javadoc 里不写带星号的通配路径：星号紧跟斜杠会提前闭合注释块，
 *   具体模式见 application.yml。）
 */
@Component
public class RateLimitRuleMatcher {

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    private final RateLimitProperties properties;

    public RateLimitRuleMatcher(RateLimitProperties properties) {
        this.properties = properties;
    }

    /**
     * @return 命中的规则；没命中时返回兜底规则（不会返回 null）
     */
    public RateLimitRule resolve(HttpServletRequest request) {
        String path = request.getRequestURI();
        String method = request.getMethod().toUpperCase(Locale.ROOT);

        List<RateLimitRule> rules = properties.getRules();
        if (rules != null) {
            for (RateLimitRule rule : rules) {
                if (matchesPath(rule, path) && matchesMethod(rule, method)) {
                    return rule;
                }
            }
        }
        return properties.getDefaultRule();
    }

    private boolean matchesPath(RateLimitRule rule, String path) {
        List<String> patterns = rule.getPaths();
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

    private boolean matchesMethod(RateLimitRule rule, String method) {
        List<String> methods = rule.getMethods();
        // 没写方法 = 不限方法。这是刻意的宽松默认：
        // 规则漏写方法时"限得更严"会误伤正常请求，"限得更宽"只是少挡一些，
        // 两种错误的代价不对称。
        if (methods == null || methods.isEmpty()) {
            return true;
        }
        for (String candidate : methods) {
            if (candidate != null && candidate.toUpperCase(Locale.ROOT).equals(method)) {
                return true;
            }
        }
        return false;
    }
}
