package com.knowledgehub.common.idempotency;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 幂等参数（knowledgehub.idempotency.*）。
 *
 * 两个 TTL 对应两种语义，这不是"多配一个值"，而是一件事的两面：
 *   ttl        客户端显式给了 Idempotency-Key —— 它声明了"这是同一个操作的重试"，
 *              用长窗口（24h）才是正确语义，否则"隔天重试"会被当成新操作。
 *   autoWindow 客户端没给 —— 服务端只能猜"这么短时间内的相同请求大概是手抖"，
 *              窗口必须短（5s）。给长了会拦掉用户的合法重复（真的想再问一遍）。
 */
@Validated
@ConfigurationProperties(prefix = "knowledgehub.idempotency")
public class IdempotencyProperties {

    /**
     * 总开关。
     *
     * 为什么需要：幂等一旦判断错（比如前端把同一个 key 复用在两个不同操作上），
     * 表现是"用户点了没反应"。线上出这种问题时，先关掉它验证"是不是幂等导致"，
     * 比回滚版本快得多。
     */
    private boolean enabled = true;

    /** 客户端显式给 Idempotency-Key 时的记录存活时间。 */
    private Duration ttl = Duration.ofHours(24);

    /** 客户端没给 key 时，自动生成去重 key 的时间窗口。 */
    private Duration autoWindow = Duration.ofSeconds(5);

    /** 参与 body 摘要的最大字节数。超过就放弃自动去重（只认 header）。 */
    private int maxBodyBytes = 65536;

    /**
     * 需要保护的路径（Ant 风格，* 匹配单层）。
     * 只对 POST/PUT/PATCH/DELETE 生效；GET 天然幂等，不拦。
     */
    private List<String> paths = new ArrayList<>();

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

    public Duration getAutoWindow() {
        return autoWindow;
    }

    public void setAutoWindow(Duration autoWindow) {
        this.autoWindow = autoWindow;
    }

    public int getMaxBodyBytes() {
        return maxBodyBytes;
    }

    public void setMaxBodyBytes(int maxBodyBytes) {
        this.maxBodyBytes = maxBodyBytes;
    }

    public List<String> getPaths() {
        return paths;
    }

    public void setPaths(List<String> paths) {
        this.paths = paths;
    }
}
