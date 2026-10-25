package com.knowledgehub.document.task.retry;

import com.knowledgehub.document.task.config.TaskProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 指数退避策略（纯计算，无 IO，便于单元测试）。
 *
 * 为什么独立成一个类而不是把公式内联在 DocumentTaskProcessor 里：
 *   退避公式是"重试机制"里最容易被面试追问、也最容易写错边界的地方
 *   （第 1 次等多久、封顶在哪、会不会指数爆炸），独立出来后可以用
 *   一组纯函数单测钉死行为，不用启动 Spring 容器。
 *
 * 公式：等待时长 = min(base * 2^(attemptCount-1), maxDelay)。
 *   attemptCount 是"本次失败前已经尝试过的次数"（领取时已 +1），
 *   所以第一次失败 attemptCount=1 → 等 base，第二次失败 attemptCount=2 → 等 2*base，
 *   依此类推。封顶 maxDelay 防止尝试次数多了之后等待时间指数爆炸。
 */
@Component
public class RetryPolicy {

    /** 指数因子封顶：2^10 之后不再翻倍，纯粹是防止移位运算溢出，实际退避早被 maxDelay 截断。 */
    private static final long MAX_EXPONENT_FACTOR = 1L << 10;

    private final TaskProperties properties;

    public RetryPolicy(TaskProperties properties) {
        this.properties = properties;
    }

    /**
     * 第 attemptCount 次尝试失败后，应等待多久再重试。
     *
     * @param attemptCount 已尝试次数（>= 1）
     */
    public Duration backoff(int attemptCount) {
        int safeAttempt = Math.max(attemptCount, 1);
        long exponent = (long) safeAttempt - 1;
        long factor = exponent >= 10 ? MAX_EXPONENT_FACTOR : (1L << exponent);

        Duration candidate = properties.getRetryBaseDelay().multipliedBy(factor);
        return candidate.compareTo(properties.getRetryMaxDelay()) > 0
                ? properties.getRetryMaxDelay()
                : candidate;
    }

    /**
     * 计算"下次允许重试"的时间点。所有时间统一 UTC，与库里其它时间一致。
     */
    public LocalDateTime availableAt(int attemptCount, LocalDateTime now) {
        return now.plus(backoff(attemptCount));
    }

    /** 重载：用当前 UTC 时间作为基准，避免调用方自己去取 UTC 时间。 */
    public LocalDateTime availableAt(int attemptCount) {
        return availableAt(attemptCount, LocalDateTime.now(ZoneOffset.UTC));
    }
}
