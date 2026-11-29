package top.rezeguard.handleService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import top.rezeguard.utils.CooldownMap;

import java.util.concurrent.Semaphore;

/**
 * AI 调用限流:全局并发上限 + 每用户冷却,防止群多时 AI 调用量随消息线性增长打爆供应商。
 * 未获得许可时按"fail-open"处理(跳过本次 AI 检测,不处罚)。
 */
@Component
public class AiRateLimiter {

    /**
     * 全局同时进行的 AI 审核调用上限。
     */
    private static final int MAX_CONCURRENT_AI_CALLS = 4;

    /**
     * 同一用户在同一群的两次 AI 审核最小间隔(毫秒)。
     */
    private static final long PER_USER_COOLDOWN_MILLIS = 1000;

    private final Semaphore globalPermits = new Semaphore(MAX_CONCURRENT_AI_CALLS);

    @Autowired
    private CooldownMap cooldownMap;

    /**
     * 尝试获取一次 AI 调用许可,成功后必须调用 {@link #release()}。
     */
    public boolean tryAcquire(String userId, String groupId) {
        if (!cooldownMap.isCooldownElapsed(userId, groupId, PER_USER_COOLDOWN_MILLIS)) {
            return false;
        }
        cooldownMap.setCooldown(userId, groupId);
        return globalPermits.tryAcquire();
    }

    public void release() {
        globalPermits.release();
    }
}
