package top.rezeguard.handleService;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.objects.Message;
import top.rezeguard.entity.AuditLog;
import top.rezeguard.sqlService.AuditLogService;

import java.util.List;

@Service
public class ModerationDryRun {
    private static final String HIT = "MOD_DRY_RUN";
    private final JdbcTemplate db;
    private final AuditLogService audit;

    public ModerationDryRun(JdbcTemplate db, AuditLogService audit) {
        this.db = db;
        this.audit = audit;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS group_moderation_dry_run ("
                + "group_id BIGINT PRIMARY KEY) ENGINE=InnoDB");
    }

    public boolean enabled(String group) {
        return !db.queryForList("SELECT group_id FROM group_moderation_dry_run WHERE group_id=?",
                Long.class, Long.parseLong(group)).isEmpty();
    }

    public void setEnabled(String group, long actor, boolean enabled) {
        long groupId = Long.parseLong(group);
        int changed = enabled
                ? db.update("INSERT IGNORE INTO group_moderation_dry_run(group_id) VALUES(?)",
                        groupId)
                : db.update("DELETE FROM group_moderation_dry_run WHERE group_id=?", groupId);
        if (changed > 0) {
            audit.record(group, Long.toString(actor), "MOD_DRY_RUN_SETTINGS", enabled ? "开启试运行" : "关闭试运行",
                    null, null);
        }
    }

    public boolean preview(Message message, String rule, String action) {
        Long target = message.getSenderChat() != null ? message.getSenderChat().getId()
                : message.getFrom() == null ? null : message.getFrom().getId();
        return preview(message.getChatId().toString(), target, message.getMessageId(), rule, action);
    }

    public boolean preview(String group, Long target, Integer messageId, String rule, String action) {
        if (!enabled(group)) return false;
        record(group, target, messageId, rule, action);
        return true;
    }

    void record(String group, Long target, Integer messageId, String rule, String action) {
        audit.record(group, target == null ? null : target.toString(), HIT, rule + " · 预计" + action, null, messageId);
    }

    public List<AuditLog> latest(String group) {
        return audit.latestByGroup(group, List.of(HIT));
    }
}
