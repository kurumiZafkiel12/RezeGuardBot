package top.rezeguard.utils.groupCaptch;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;


/**
 * 验证码答案存储:userId|groupId -> answer。
 * 优化:增加 userId -> 活跃会话键 的二级索引,消除原版按 userId 全表线性遍历(O(n)),
 * 同一用户同时进入多个验证群时,以最新一次验证会话为准。
 */
@Component
public class CaptchaManager {
    private final Map<String, String> userToGroupForAnswer = new ConcurrentHashMap<>();

    /**
     * userId -> 最近一次验证会话的复合键(userId|groupId),O(1) 反查。
     */
    private final Map<String, String> userActiveKey = new ConcurrentHashMap<>();

    public void updateUserMapping(String userId, String groupId, String answer) {
        String key = userId + "|" + groupId;
        userToGroupForAnswer.put(key, answer);
        userActiveKey.put(userId, key);
    }

    public String getGroupIdForUser(String userId) {
        String key = userActiveKey.get(userId);
        if (key == null) {
            return null;
        }
        return userToGroupForAnswer.containsKey(key) ? key.split("\\|")[1] : null;
    }

    public String getAnswerForUser(String userId) {
        String key = userActiveKey.get(userId);
        if (key == null) {
            return null;
        }
        return userToGroupForAnswer.get(key);
    }


    public void clearMappingsForUser(String userId, String groupId) {
        String key = userId + "|" + groupId;
        userActiveKey.remove(userId, key);
        userToGroupForAnswer.remove(key);
    }

    public void clearMappingsForUser(String userId) {
        String key = userActiveKey.remove(userId);
        if (key != null) {
            userToGroupForAnswer.remove(key);
        }
    }

}
