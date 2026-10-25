package com.knowledgehub.document.task.retry;

import com.knowledgehub.document.task.config.TaskProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 退避公式的纯函数单测，不启动 Spring 容器。
 *
 * 用 TaskProperties 的默认值（base=30s, max=5min）验证公式边界：
 *   第 1 次失败等 base，第 2 次翻倍，第 3 次再翻倍，超过 max 时封顶。
 */
class RetryPolicyTest {

    private final RetryPolicy policy = new RetryPolicy(new TaskProperties());

    @Test
    void firstFailureWaitsBaseDelay() {
        assertEquals(Duration.ofSeconds(30), policy.backoff(1));
    }

    @Test
    void delayDoublesEachRetry() {
        assertEquals(Duration.ofMinutes(1), policy.backoff(2));
        assertEquals(Duration.ofMinutes(2), policy.backoff(3));
        assertEquals(Duration.ofMinutes(4), policy.backoff(4));
    }

    @Test
    void delayCapsAtMaxDelay() {
        // 2^4 * 30s = 480s = 8min，超过 max 5min，必须封顶
        assertEquals(Duration.ofMinutes(5), policy.backoff(5));
        assertEquals(Duration.ofMinutes(5), policy.backoff(10));
    }

    @Test
    void nonPositiveAttemptIsTreatedAsFirstAttempt() {
        assertEquals(Duration.ofSeconds(30), policy.backoff(0));
        assertEquals(Duration.ofSeconds(30), policy.backoff(-3));
    }
}
