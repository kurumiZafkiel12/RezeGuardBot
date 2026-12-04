package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatAdministrators;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.ChatMemberUpdated;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberRestricted;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import top.rezeguard.sqlService.AuditLogService;

import java.time.Instant;

@Slf4j
@Service
public class AdminActionAlerts {
    private final JdbcTemplate db;
    private final AuditLogService audit;
    private final TaskScheduler scheduler;

    public AdminActionAlerts(JdbcTemplate db, AuditLogService audit, TaskScheduler scheduler) {
        this.db = db;
        this.audit = audit;
        this.scheduler = scheduler;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS admin_removal_event (group_id BIGINT NOT NULL, actor BIGINT NOT NULL,"
                + " target BIGINT NOT NULL, happened_at BIGINT NOT NULL, PRIMARY KEY(group_id,actor,target),"
                + " KEY removal_expiry(happened_at)) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS admin_removal_alert (group_id BIGINT NOT NULL, actor BIGINT NOT NULL,"
                + " opened_at BIGINT NOT NULL DEFAULT 0, pending_count INT NOT NULL DEFAULT 0,"
                + " next_at BIGINT NOT NULL DEFAULT 0, PRIMARY KEY(group_id,actor), KEY alert_work(next_at)) ENGINE=InnoDB");
    }

    public void start(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                long time = now();
                for (Alert alert : db.query("SELECT group_id,actor,opened_at,pending_count FROM admin_removal_alert"
                        + " WHERE next_at>0 AND next_at<=? ORDER BY next_at LIMIT 12",
                        (rs, row) -> new Alert(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getInt(4)), time)) {
                    deliver(sender, alert);
                }
                db.update("DELETE FROM admin_removal_event WHERE happened_at<? LIMIT 200", time - 300);
                db.update("DELETE FROM admin_removal_alert WHERE next_at=0 AND opened_at<? LIMIT 100", time - 86400);
            } catch (RuntimeException e) {
                log.warn("异常踢人告警队列处理失败", e);
            }
        }, 2000);
    }

    public void memberUpdate(ChatMemberUpdated event) {
        if (event.getChat() == null || !(event.getChat().isGroupChat() || event.getChat().isSuperGroupChat())
                || event.getFrom() == null || Boolean.TRUE.equals(event.getFrom().getIsBot()) || event.getDate() == null
                || event.getNewChatMember() == null || event.getNewChatMember().getUser() == null) return;
        ChatMember latest = event.getNewChatMember();
        long actor = event.getFrom().getId(), target = latest.getUser().getId();
        if (actor == target) return;
        if ("kicked".equals(latest.getStatus()) || "left".equals(latest.getStatus()) && present(event.getOldChatMember())) {
            record(event.getChat().getId(), actor, target, event.getDate());
        }
    }

    public void confirmed(long group, long actor, long target) {
        record(group, actor, target, now());
    }

    private void record(long group, long actor, long target, long eventAt) {
        long time = now();
        if (group >= 0 || actor <= 0 || target <= 0 || actor == target || eventAt <= time - 60 || eventAt > time + 5) return;
        try {
            db.update("INSERT INTO admin_removal_event(group_id,actor,target,happened_at) VALUES(?,?,?,?)"
                    + " ON DUPLICATE KEY UPDATE happened_at=GREATEST(happened_at,VALUES(happened_at))",
                    group, actor, target, eventAt);
            Integer count = db.queryForObject("SELECT COUNT(*) FROM admin_removal_event WHERE group_id=? AND actor=?"
                    + " AND happened_at>?", Integer.class, group, actor, time - 60);
            if (count == null || count < 5) return;
            db.update("INSERT IGNORE INTO admin_removal_alert(group_id,actor) VALUES(?,?)", group, actor);
            if (db.update("UPDATE admin_removal_alert SET opened_at=?,pending_count=?,next_at=?"
                    + " WHERE group_id=? AND actor=? AND pending_count=0 AND opened_at<=?",
                    time, count, time, group, actor, time - 60) == 1) {
                audit.record(Long.toString(group), Long.toString(actor), "ADMIN_REMOVAL_ALERT",
                        "同一操作者 60 秒内封禁或踢出 " + count + " 名成员", null, null);
            }
        } catch (RuntimeException e) {
            log.warn("异常踢人事件记录失败：group={}, actor={}", group, actor, e);
        }
    }

    private void deliver(AbsSender sender, Alert alert) {
        long time = now();
        if (db.update("UPDATE admin_removal_alert SET next_at=? WHERE group_id=? AND actor=?"
                + " AND opened_at=? AND next_at>0 AND next_at<=?", time + 60, alert.group, alert.actor, alert.opened, time) != 1) return;
        try {
            var admins = sender.execute(GetChatAdministrators.builder().chatId(Long.toString(alert.group)).build());
            if (admins != null) {
                for (ChatMember member : admins) {
                    if (member instanceof ChatMemberOwner && sender.execute(SendMessage.builder()
                            .chatId(member.getUser().getId().toString())
                            .text("⚠️ 管理员异常批量处置\n群 " + alert.group + "\n管理员 " + alert.actor
                                    + " 在 60 秒内封禁或踢出 " + alert.count + " 名成员。").build()) != null) {
                        finish(alert);
                        return;
                    }
                }
            }
        } catch (TelegramApiRequestException e) {
            if (Integer.valueOf(403).equals(e.getErrorCode())) finish(alert);
            Integer after = e.getParameters() == null ? null : e.getParameters().getRetryAfter();
            if (after != null && after > 60) {
                db.update("UPDATE admin_removal_alert SET next_at=? WHERE group_id=? AND actor=? AND opened_at=?",
                        time + after, alert.group, alert.actor, alert.opened);
            }
        } catch (TelegramApiException e) {
            log.debug("群主私聊告警未确认：group={}", alert.group, e);
        }
        if (time - alert.opened > 3600) finish(alert);
    }

    private void finish(Alert alert) {
        db.update("UPDATE admin_removal_alert SET next_at=0,pending_count=0 WHERE group_id=? AND actor=? AND opened_at=?",
                alert.group, alert.actor, alert.opened);
    }

    static boolean present(ChatMember member) {
        return member != null && ("member".equals(member.getStatus()) || "administrator".equals(member.getStatus())
                || "creator".equals(member.getStatus())
                || member instanceof ChatMemberRestricted restricted && Boolean.TRUE.equals(restricted.getIsMember()));
    }

    private static long now() { return Instant.now().getEpochSecond(); }
    private record Alert(long group, long actor, long opened, int count) {}
}
