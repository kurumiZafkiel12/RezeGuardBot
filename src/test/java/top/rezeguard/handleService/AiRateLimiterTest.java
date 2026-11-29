package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
class AiRateLimiterTest {
    private final AiRateLimiter limiter = new AiRateLimiter();

    @Test
    void cooldownIsPerSenderAndGroup() {
        assertTrue(limiter.tryAcquire("user", "group"));
        limiter.release();
        assertFalse(limiter.tryAcquire("user", "group"));
        assertTrue(limiter.tryAcquire("user", "another"));
    }

    @Test
    void saturationDoesNotConsumeRejectedCooldown() {
        assertTrue(limiter.tryAcquire("one", "group"));
        assertTrue(limiter.tryAcquire("two", "group"));
        assertFalse(limiter.tryAcquire("three", "group"));
        limiter.release();
        assertTrue(limiter.tryAcquire("three", "group"));
    }
}
