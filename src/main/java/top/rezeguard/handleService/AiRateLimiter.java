package top.rezeguard.handleService;

import org.springframework.stereotype.Component;
import top.rezeguard.utils.CooldownMap;

import java.util.concurrent.Semaphore;

@Component
public class AiRateLimiter {

    private static final long PER_USER_COOLDOWN_MILLIS = 1000;

    public enum Channel {
        TEXT, MEDIA
    }

    private final Lane text = new Lane();
    private final Lane media = new Lane();

    public boolean tryAcquire(Channel channel, String userId, String groupId) {
        Lane lane = lane(channel);
        if (!lane.permits.tryAcquire()) {
            return false;
        }
        if (lane.cooldowns.tryStartCooldown(userId, groupId, PER_USER_COOLDOWN_MILLIS)) {
            return true;
        }
        lane.permits.release();
        return false;
    }

    public void release(Channel channel) {
        lane(channel).permits.release();
    }

    private Lane lane(Channel channel) {
        return channel == Channel.TEXT ? text : media;
    }

    private static class Lane {
        // Keep the total at four concurrent requests while reserving capacity for both channels.
        private final Semaphore permits = new Semaphore(2);
        private final CooldownMap cooldowns = new CooldownMap();
    }
}
