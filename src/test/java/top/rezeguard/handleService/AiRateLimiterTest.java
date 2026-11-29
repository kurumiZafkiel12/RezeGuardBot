package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static top.rezeguard.handleService.AiRateLimiter.Channel.MEDIA;
import static top.rezeguard.handleService.AiRateLimiter.Channel.TEXT;

class AiRateLimiterTest {
    private final AiRateLimiter limiter = new AiRateLimiter();

    @Test
    void sameMemberHasIndependentTextAndMediaCooldowns() {
        assertTrue(limiter.tryAcquire(TEXT, "user", "group"));
        assertTrue(limiter.tryAcquire(MEDIA, "user", "group"));
        limiter.release(TEXT);
        limiter.release(MEDIA);
        assertFalse(limiter.tryAcquire(TEXT, "user", "group"));
        assertFalse(limiter.tryAcquire(MEDIA, "user", "group"));
    }

    @Test
    void textSaturationKeepsMediaCapacityAndDoesNotConsumeRejectedCooldown() {
        assertTrue(limiter.tryAcquire(TEXT, "one", "group"));
        assertTrue(limiter.tryAcquire(TEXT, "two", "group"));
        assertFalse(limiter.tryAcquire(TEXT, "three", "group"));
        assertTrue(limiter.tryAcquire(MEDIA, "three", "group"));
        limiter.release(TEXT);
        assertTrue(limiter.tryAcquire(TEXT, "three", "group"));
    }
}
