package com.knowledgehub.knowledge.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * 知识库基础信息缓存参数（knowledgehub.cache.kb.*）。
 *
 * 为什么 TTL 与空值 TTL 分开两个值：
 *   它们防的是两件事。ttl 防"删缓存失败后的一致性问题"（兜底自愈），
 *   空值 ttl 防"用不存在的 id 刷接口"（穿透）。
 *   前者宁长勿短（短了命中率低，缓存等于白做），后者宁短勿长
 *   （长了会把新建对象的可见性拖慢）。一个值无法同时满足两种倾向。
 */
@Validated
@ConfigurationProperties(prefix = "knowledgehub.cache.kb")
public class KbCacheProperties {

    /**
     * 总开关。
     *
     * 保留它的唯一用途是"出问题时能一键关掉缓存回到纯数据库"：
     * 缓存引入的问题（读到旧值）在排查时最难判断的一点是"到底是不是缓存导致的"。
     * 有个开关，把怀疑对象排除掉只需要改一行配置，
     * 而不是回滚代码、重新打包、重新部署。
     */
    private boolean enabled = true;

    /** 正常值的存活时间。 */
    private Duration ttl = Duration.ofMinutes(5);

    /** 空值标记的存活时间。必须显著小于 ttl。 */
    private Duration nullTtl = Duration.ofMinutes(1);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Duration getTtl() {
        return ttl;
    }

    public void setTtl(Duration ttl) {
        this.ttl = ttl;
    }

    public Duration getNullTtl() {
        return nullTtl;
    }

    public void setNullTtl(Duration nullTtl) {
        this.nullTtl = nullTtl;
    }
}
