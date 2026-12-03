package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;

import java.time.Instant;
import java.util.List;

@Slf4j
@Service
public class ReviewNotifications {
    private static final int MAX_ATTEMPTS = 5;
    private static final long LEASE_SECONDS = 120;
    private final JdbcTemplate db;
    private final TaskScheduler scheduler;

    public ReviewNotifications(JdbcTemplate db, TaskScheduler scheduler) {
        this.db = db;
        this.scheduler = scheduler;
    }

    void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS punishment_review_notice (audit_id BIGINT NOT NULL,"
                + " event_no TINYINT NOT NULL, outcome VARCHAR(16) NOT NULL, available_at BIGINT NOT NULL,"
                + " attempts INT NOT NULL DEFAULT 0, state VARCHAR(12) NOT NULL DEFAULT 'queued',"
                + " PRIMARY KEY(audit_id,event_no), KEY review_notice_due(state,available_at),"
                + " CONSTRAINT review_notice_parent FOREIGN KEY(audit_id) REFERENCES punishment_review(audit_id)"
                + " ON DELETE CASCADE) ENGINE=InnoDB");
    }

    void enqueue(long id, boolean correctionFollowUp, String outcome) {
        db.update("INSERT INTO punishment_review_notice(audit_id,event_no,outcome,available_at)"
                        + " SELECT r.audit_id,?,?,? FROM punishment_review r JOIN auditlog a ON a.rid=r.audit_id"
                        + " WHERE r.audit_id=? AND r.appealed_at IS NOT NULL AND a.userId REGEXP '^[1-9][0-9]{0,18}$'"
                        + " ON DUPLICATE KEY UPDATE outcome=punishment_review_notice.outcome",
                correctionFollowUp ? 2 : 1, outcome, now(), id);
    }

    public void start(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                deliverDue(sender);
            } catch (RuntimeException e) {
                log.warn("申诉通知任务暂时失败", e);
            }
        }, 15000);
    }

    void deliverDue(AbsSender sender) {
        long time = now();
        db.update("UPDATE punishment_review_notice SET state='exhausted'"
                + " WHERE state='queued' AND attempts>=? AND available_at<=?", MAX_ATTEMPTS, time);
        List<Notice> due = db.query("SELECT n.audit_id,n.event_no,n.outcome,n.attempts,a.userId,a.groupId"
                        + " FROM punishment_review_notice n JOIN auditlog a ON a.rid=n.audit_id"
                        + " WHERE n.state='queued' AND n.available_at<=? AND n.attempts<?"
                        + " AND (n.event_no=1 OR NOT EXISTS (SELECT 1 FROM punishment_review_notice earlier"
                        + " WHERE earlier.audit_id=n.audit_id AND earlier.event_no=1 AND earlier.state='queued'))"
                        + " ORDER BY n.available_at,n.audit_id LIMIT 10",
                (rs, row) -> new Notice(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getInt(4),
                        rs.getString(5), rs.getString(6)), time, MAX_ATTEMPTS);
        for (Notice notice : due) {
            long claimedAt = now();
            if (db.update("UPDATE punishment_review_notice SET attempts=attempts+1,available_at=?"
                            + " WHERE audit_id=? AND event_no=? AND state='queued' AND attempts=? AND available_at<=?",
                    claimedAt + LEASE_SECONDS, notice.id, notice.event, notice.attempts, claimedAt) != 1) continue;
            if (!deliver(sender, notice)) break;
        }
    }

    private boolean deliver(AbsSender sender, Notice notice) {
        try {
            if (sender.execute(SendMessage.builder().chatId(notice.recipient).text(text(notice)).build()) != null) {
                finish(notice, "sent", now());
            } else {
                retry(notice, 0);
            }
        } catch (TelegramApiRequestException e) {
            Integer code = e.getErrorCode();
            if (Integer.valueOf(400).equals(code) || Integer.valueOf(403).equals(code)) {
                finish(notice, "unreachable", now());
            } else {
                Integer after = e.getParameters() == null ? null : e.getParameters().getRetryAfter();
                retry(notice, after == null ? 0 : after.longValue());
            }
            return !Integer.valueOf(429).equals(code);
        } catch (TelegramApiException e) {
            retry(notice, 0);
        }
        return true;
    }

    private void retry(Notice notice, long retryAfter) {
        long delay = Math.max(retryAfter, 30L << notice.attempts);
        finish(notice, notice.attempts + 1 == MAX_ATTEMPTS ? "exhausted" : "queued", now() + delay);
    }

    private void finish(Notice notice, String state, long availableAt) {
        db.update("UPDATE punishment_review_notice SET state=?,available_at=?"
                        + " WHERE audit_id=? AND event_no=? AND state='queued' AND attempts=?",
                state, availableAt, notice.id, notice.event, notice.attempts + 1);
    }

    private long now() {
        return Instant.now().getEpochSecond();
    }

    private String text(Notice notice) {
        String result;
        switch (notice.outcome) {
            case "upheld": result = "复核结论为维持处置。"; break;
            case "correction": result = "复核结论为需纠正，等待管理员跟进。"; break;
            case "completed": result = "管理员已登记纠正完成。"; break;
            default: result = "管理员已登记无需进一步处理。";
        }
        return "群组 " + notice.group + " · 申诉 #" + notice.id + "\n" + result
                + "\n发送 /mycases " + notice.group + " 查看状态。";
    }

    private static final class Notice {
        final long id;
        final int event, attempts;
        final String outcome, recipient, group;

        Notice(long id, int event, String outcome, int attempts, String recipient, String group) {
            this.id = id;
            this.event = event;
            this.outcome = outcome;
            this.attempts = attempts;
            this.recipient = recipient;
            this.group = group;
        }
    }
}
