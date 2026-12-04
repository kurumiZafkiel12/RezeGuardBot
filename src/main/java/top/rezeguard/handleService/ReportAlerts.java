package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatAdministrators;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
public class ReportAlerts {
    private static final int MAX_ATTEMPTS = 8;
    private final GovernanceFeed feed;
    private final JdbcTemplate db;
    private final TaskScheduler scheduler;

    public ReportAlerts(GovernanceFeed feed, JdbcTemplate db, TaskScheduler scheduler) {
        this.feed = feed;
        this.db = db;
        this.scheduler = scheduler;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS moderator_report_notice (report_id BIGINT PRIMARY KEY,"
                + " chat_username VARCHAR(64), available_at BIGINT NOT NULL, attempts INT NOT NULL DEFAULT 0,"
                + " state VARCHAR(12) NOT NULL DEFAULT 'queued', KEY report_notice_due(state,available_at),"
                + " CONSTRAINT report_notice_parent FOREIGN KEY(report_id) REFERENCES moderator_report(id) ON DELETE CASCADE)"
                + " ENGINE=InnoDB");
    }

    void enqueue(long report, String username) {
        String safeName = username != null && username.matches("[A-Za-z0-9_]{1,64}") ? username : null;
        db.update("INSERT IGNORE INTO moderator_report_notice(report_id,chat_username,available_at) VALUES(?,?,?)",
                report, safeName, now());
    }

    public void start(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                deliverDue(sender);
            } catch (RuntimeException e) {
                log.warn("举报通知队列暂时不可用", e);
            }
        }, 2000);
    }

    private void deliverDue(AbsSender sender) {
        long time = now();
        db.update("UPDATE moderator_report_notice SET state='exhausted' WHERE state='queued' AND attempts>=? AND available_at<=?",
                MAX_ATTEMPTS, time);
        for (Notice notice : db.query("SELECT n.report_id,r.group_id,r.message_id,n.chat_username,n.attempts,r.state"
                        + " FROM moderator_report_notice n JOIN moderator_report r ON r.id=n.report_id"
                        + " WHERE n.state='queued' AND n.available_at<=? AND n.attempts<? ORDER BY n.available_at LIMIT 12",
                (rs, row) -> new Notice(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4),
                        rs.getInt(5), rs.getString(6)), time, MAX_ATTEMPTS)) {
            if (!"pending".equals(notice.reportState)) {
                db.update("UPDATE moderator_report_notice SET state='closed' WHERE report_id=? AND state='queued'", notice.id);
                continue;
            }
            if (db.update("UPDATE moderator_report_notice SET available_at=?,attempts=attempts+1"
                            + " WHERE report_id=? AND state='queued' AND attempts=? AND available_at<=?",
                    time + 120, notice.id, notice.attempts, time) != 1) continue;
            int delay = 0;
            boolean sent = false;
            try {
                sent = send(sender, notice);
            } catch (TelegramApiRequestException e) {
                Integer after = e.getParameters() == null ? null : e.getParameters().getRetryAfter();
                delay = after == null ? 0 : after;
            } catch (TelegramApiException e) {
                log.debug("举报通知暂未确认：report={}", notice.id, e);
            }
            if (sent) {
                finish(notice, "sent", now());
            } else {
                int retry = Math.max(delay, 3 << notice.attempts);
                finish(notice, notice.attempts + 1 == MAX_ATTEMPTS ? "exhausted" : "queued", now() + retry);
                if (delay > 0) break;
            }
        }
    }

    private void finish(Notice notice, String state, long available) {
        db.update("UPDATE moderator_report_notice SET state=?,available_at=? WHERE report_id=? AND state='queued' AND attempts=?",
                state, available, notice.id, notice.attempts + 1);
        if ("exhausted".equals(state)) log.warn("举报通知重试耗尽，仍可在待办查看：report={}", notice.id);
    }

    private boolean send(AbsSender sender, Notice notice) throws TelegramApiException {
        Long channel = feed.channel(notice.group);
        if (channel != null && publish(sender, channel, notice)) return true;
        var administrators = sender.execute(GetChatAdministrators.builder().chatId(Long.toString(notice.group)).build());
        if (administrators != null) {
            for (var admin : administrators) {
                if (admin instanceof ChatMemberOwner) {
                    return publish(sender, admin.getUser().getId(), notice);
                }
            }
        }
        return false;
    }

    private boolean publish(AbsSender sender, long chat, Notice notice) throws TelegramApiException {
        String prefix = "gov:r:" + notice.group + ":" + notice.id + ":";
        List<InlineKeyboardButton> actions = new ArrayList<>(List.of(
                GovernanceCallbacks.callback("删消息", prefix + "d"), GovernanceCallbacks.callback("禁言 1h", prefix + "m"),
                GovernanceCallbacks.callback("封禁", prefix + "b"), GovernanceCallbacks.callback("忽略", prefix + "i")));
        if (notice.username != null) {
            actions.add(InlineKeyboardButton.builder().text("查看原消息")
                    .url("https://t.me/" + notice.username + "/" + notice.message).build());
        } else if (Long.toString(notice.group).startsWith("-100")) {
            actions.add(InlineKeyboardButton.builder().text("查看原消息")
                    .url("https://t.me/c/" + Long.toString(notice.group).substring(4) + "/" + notice.message).build());
        }
        try {
            return sender.execute(SendMessage.builder().chatId(Long.toString(chat))
                    .text("待处理举报 #" + notice.id + " · 群 " + notice.group + "\n原消息 ID " + notice.message)
                    .replyMarkup(GovernanceCallbacks.buttons(actions)).build()) != null;
        } catch (TelegramApiException e) {
            if (e instanceof TelegramApiRequestException request && Integer.valueOf(429).equals(request.getErrorCode())) throw e;
            log.debug("无法递送举报通知：group={}, report={}, chat={}", notice.group, notice.id, chat, e);
            return false;
        }
    }

    private static long now() { return Instant.now().getEpochSecond(); }
    private record Notice(long id, long group, int message, String username, int attempts, String reportState) {}
}
