package top.rezeguard.handleService;

import org.springframework.stereotype.Component;
import top.rezeguard.utils.CooldownMap;

import java.util.concurrent.Semaphore;

@Component
public class AiRateLimiter {

    private static final long PER_USER_COOLDOWN_MILLIS = 1000;

    private final Semaphore permits = new Semaphore(2);
    private final CooldownMap cooldowns = new CooldownMap();

    public boolean tryAcquire(String userId, String groupId) {
        if (!permits.tryAcquire()) return false;
        if (cooldowns.tryStartCooldown(userId, groupId, PER_USER_COOLDOWN_MILLIS)) return true;
        permits.release();
        return false;
    }

    public void release() {
        permits.release();
    }
}
