package top.rezeguard.utils.aiMessageCheck;

import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class AuditStatus {
    public enum Outcome {
        DISABLED("审核关闭"), ADMIN("管理员豁免"), NO_RECORD("缺少成员审核记录"),
        TRUSTED("文字信任豁免"), RATE_LIMIT("限流或冷却"), QUEUE_FULL("聚合队列已满"),
        DOWNLOAD_FAILED("媒体获取失败"), NO_IMAGE("没有可送审的图片"),
        INVALID_RESULT("模型调用失败或返回无效"), PROCESSING_ERROR("审核流程异常"), REVIEWED("已收到模型判定"),
        DELETED("已删除违规消息"), DELETE_REJECTED("Telegram 未确认删除"),
        DELETE_FORBIDDEN("删除失败：权限不足"), DELETE_MISSING("删除失败：消息不存在或不能删除"),
        DELETE_RATE_LIMIT("删除失败：Telegram 限流"), DELETE_ERROR("删除失败：其他 Telegram 错误");

        private final String label;

        Outcome(String label) {
            this.label = label;
        }
    }

    private final Map<String, EnumMap<Outcome, Long>> groups = new LinkedHashMap<>(16, .75f, true);

    public synchronized void record(String group, Outcome outcome) {
        EnumMap<Outcome, Long> counts = groups.computeIfAbsent(group, key -> new EnumMap<>(Outcome.class));
        counts.merge(outcome, 1L, Long::sum);
        if (groups.size() > 512) groups.remove(groups.keySet().iterator().next());
    }

    public synchronized String describe(String group) {
        Map<Outcome, Long> counts = groups.get(group);
        if (counts == null || counts.isEmpty()) return "暂无审核记录。";
        StringBuilder result = new StringBuilder();
        counts.forEach((outcome, count) -> result.append('\n').append(outcome.label).append("：").append(count));
        return result.toString();
    }
}