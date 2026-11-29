package top.rezeguard.utils;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class CooldownMap {

    private final Map<UserIdGroupIdKey, Long> cooldownData = new ConcurrentHashMap<>();

    public void setCooldown(String userId, String groupId) {
        UserIdGroupIdKey key = new UserIdGroupIdKey(userId, groupId);
        cooldownData.put(key, System.currentTimeMillis());
    }

    public boolean isCooldownElapsed(String userId, String groupId, long cooldownMillis) {
        UserIdGroupIdKey key = new UserIdGroupIdKey(userId, groupId);
        Long lastAccessTime = cooldownData.get(key);
        if (lastAccessTime == null) {
            return true;
        }
        return System.currentTimeMillis() - lastAccessTime > cooldownMillis;
    }

    public boolean tryStartCooldown(String userId, String groupId, long cooldownMillis) {
        AtomicBoolean started = new AtomicBoolean();
        cooldownData.compute(new UserIdGroupIdKey(userId, groupId), (key, previous) -> {
            long now = System.currentTimeMillis();
            if (previous != null && now - previous < cooldownMillis) {
                return previous;
            }
            started.set(true);
            return now;
        });
        return started.get();
    }

    private static class UserIdGroupIdKey {
        private final String userId;
        private final String groupId;

        public UserIdGroupIdKey(String userId, String groupId) {
            this.userId = userId;
            this.groupId = groupId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            UserIdGroupIdKey that = (UserIdGroupIdKey) o;
            return userId.equals(that.userId) && groupId.equals(that.groupId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(userId, groupId);
        }
    }
}