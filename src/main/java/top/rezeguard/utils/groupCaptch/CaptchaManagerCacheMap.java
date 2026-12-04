package top.rezeguard.utils.groupCaptch;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;


@Slf4j
@Component
public class CaptchaManagerCacheMap {

    private static final String REDIS_PREFIX = "reze:captcha:session:";
    private static final Duration SESSION_TTL = Duration.ofMinutes(5);

    @Autowired(required = false)
    private StringRedisTemplate redis;

    private final Object[] locks = java.util.stream.IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();

    public Object lock(String userId, String groupId) {
        return locks[Math.floorMod(createKey(userId, groupId).hashCode(), locks.length)];
    }

    private final Map<String, UserGroupInfo> userToGroupInfoMap = new ConcurrentHashMap<>();

    // 内部类来存储群组的attempt和messageId信息
    private static class UserGroupInfo {
        private final Integer attempt;
        private final Integer messageId;

        public UserGroupInfo(Integer attempt, Integer messageId) {
            this.attempt = attempt;
            this.messageId = messageId;
        }

        public Integer getAttempt() {
            return attempt;
        }

        public Integer getMessageId() {
            return messageId;
        }
    }

    private String createKey(String userId, String groupId) {
        return userId + "|" + groupId;
    }

    private String redisKey(String userId, String groupId) {
        return REDIS_PREFIX + userId + ":" + groupId;
    }

    public void updateUserMapping(String userId, String groupId, Integer attempt, Integer messageId) {
        userToGroupInfoMap.put(createKey(userId, groupId), new UserGroupInfo(attempt, messageId));
        if (redis != null) {
            try {
                String payload = (attempt == null ? "" : attempt) + ":" + (messageId == null ? "" : messageId);
                redis.opsForValue().set(redisKey(userId, groupId), payload, SESSION_TTL);
            } catch (RuntimeException e) {
                log.debug("Redis captcha session write skipped: userId={}, groupId={}", userId, groupId);
            }
        }
    }

    private UserGroupInfo resolveInfo(String userId, String groupId) {
        String key = createKey(userId, groupId);
        UserGroupInfo info = userToGroupInfoMap.get(key);
        if (info != null || redis == null) {
            return info;
        }
        try {
            String raw = redis.opsForValue().get(redisKey(userId, groupId));
            if (raw == null || !raw.contains(":")) return null;
            String[] parts = raw.split(":", 2);
            Integer attempt = parts[0].isEmpty() ? null : Integer.parseInt(parts[0]);
            Integer messageId = parts[1].isEmpty() ? null : Integer.parseInt(parts[1]);
            UserGroupInfo restored = new UserGroupInfo(attempt, messageId);
            userToGroupInfoMap.put(key, restored);
            return restored;
        } catch (RuntimeException e) {
            log.debug("Redis captcha session read skipped: userId={}, groupId={}", userId, groupId);
            return null;
        }
    }

    public Integer getAttemptForUser(String userId, String groupId) {
        UserGroupInfo info = resolveInfo(userId, groupId);
        return info == null ? null : info.getAttempt();
    }

    public Integer getMessageIdForUser(String userId, String groupId) {
        UserGroupInfo info = resolveInfo(userId, groupId);
        return info == null ? null : info.getMessageId();
    }

    public void clearMappingsForUser(String userId, String groupId) {
        userToGroupInfoMap.remove(createKey(userId, groupId));
        if (redis != null) {
            try {
                redis.delete(redisKey(userId, groupId));
            } catch (RuntimeException e) {
                log.debug("Redis captcha session delete skipped: userId={}, groupId={}", userId, groupId);
            }
        }
    }
}