package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

@Slf4j
@Service
public class GovernanceFeed {
    private final JdbcTemplate db;
    private final TaskScheduler scheduler;
    private final TransactionTemplate transactions;

    public GovernanceFeed(JdbcTemplate db, TaskScheduler scheduler, TransactionTemplate transactions) {
        this.db = db;
        this.scheduler = scheduler;
        this.transactions = transactions;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS governance_feed (group_id BIGINT PRIMARY KEY,"
                + " channel_id BIGINT NOT NULL, cursor_id BIGINT NOT NULL) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS governance_audit_delivery (audit_id BIGINT PRIMARY KEY,"
                + " group_id BIGINT NOT NULL, channel_id BIGINT NOT NULL, available_at BIGINT NOT NULL DEFAULT 0,"
                + " KEY governance_delivery_group(group_id,channel_id,audit_id),"
                + " CONSTRAINT governance_delivery_audit FOREIGN KEY(audit_id) REFERENCES auditlog(rid) ON DELETE CASCADE)"
                + " ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS governance_audit_migration (id TINYINT PRIMARY KEY) ENGINE=InnoDB");
        transactions.executeWithoutResult(status -> {
            if (db.update("INSERT IGNORE INTO governance_audit_migration(id) VALUES(1)") != 1) return;
            for (Feed feed : db.query("SELECT group_id,channel_id,cursor_id FROM governance_feed",
                    (rs, row) -> new Feed(rs.getLong(1), rs.getLong(2), rs.getLong(3)))) {
                // The legacy cursor is only used once to preserve outstanding deliveries from the previous build.
                db.update("INSERT IGNORE INTO governance_audit_delivery(audit_id,group_id,channel_id)"
                        + " SELECT rid,?,? FROM auditlog WHERE groupId=? AND rid>?",
                        feed.group, feed.channel, Long.toString(feed.group), feed.cursor);
            }
        });
    }

    public void enqueue(String groupId, long auditId) {
        if (groupId == null || !groupId.matches("-?[0-9]{1,18}")) return;
        db.update("INSERT INTO governance_audit_delivery(audit_id,group_id,channel_id)"
                + " SELECT ?,group_id,channel_id FROM governance_feed WHERE group_id=?", auditId, Long.parseLong(groupId));
    }

    public void start(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                deliver(sender);
            } catch (RuntimeException e) {
                log.warn("治理日志递送查询失败", e);
            }
        }, 3000);
    }

    synchronized void setChannel(long group, Long channel) {
        transactions.executeWithoutResult(status -> {
            if (channel == null) {
                db.update("DELETE FROM governance_feed WHERE group_id=?", group);
                db.update("DELETE FROM governance_audit_delivery WHERE group_id=?", group);
                return;
            }
            db.update("INSERT INTO governance_feed(group_id,channel_id,cursor_id) VALUES(?,?,0)"
                    + " ON DUPLICATE KEY UPDATE cursor_id=IF(channel_id=VALUES(channel_id),cursor_id,VALUES(cursor_id)),"
                    + " channel_id=VALUES(channel_id)", group, channel);
            db.update("DELETE FROM governance_audit_delivery WHERE group_id=? AND channel_id<>?", group, channel);
        });
    }

    public Long channel(long group) {
        var channels = db.queryForList("SELECT channel_id FROM governance_feed WHERE group_id=?", Long.class, group);
        return channels.isEmpty() ? null : channels.get(0);
    }

    synchronized void deliver(AbsSender sender) {
        List<Feed> feeds = db.query("SELECT group_id,channel_id,cursor_id FROM governance_feed f"
                        + " WHERE EXISTS (SELECT 1 FROM governance_audit_delivery d"
                        + " WHERE d.group_id=f.group_id AND d.channel_id=f.channel_id)",
                (rs, row) -> new Feed(rs.getLong(1), rs.getLong(2), rs.getLong(3)));
        for (Feed feed : feeds) {
            try {
                for (Delivery delivery : pending(feed)) {
                    Entry entry = delivery.entry;
                    long time = now();
                    if (delivery.available > time) break;
                    long lease = time + 120;
                    if (db.update("UPDATE governance_audit_delivery SET available_at=?"
                            + " WHERE audit_id=? AND channel_id=? AND available_at<=?", lease, entry.id, feed.channel, time) != 1) break;
                    SendMessage message = SendMessage.builder().chatId(Long.toString(feed.channel))
                            .text("群管审计 #" + entry.id + " · 群 " + feed.group + "\n" + entry.action
                                    + (entry.user == null ? "" : " · 成员 " + entry.user)
                                    + (entry.reason == null ? "" : "\n" + entry.reason)).build();
                    if (entry.sanction != null && entry.sanction.matches("sanction:[0-9a-f]{32}:[mb]")) {
                        message.setReplyMarkup(GovernanceCallbacks.buttons(List.of(
                                GovernanceCallbacks.callback("↩️ 撤销处罚", "gov:u:" + feed.group + ":" + entry.id))));
                    }
                    try {
                        if (sender.execute(message) == null) {
                            retry(entry.id, lease, 5);
                            break;
                        }
                    } catch (TelegramApiException e) {
                        Integer delay = e instanceof TelegramApiRequestException request && request.getParameters() != null
                                ? request.getParameters().getRetryAfter() : null;
                        retry(entry.id, lease, delay == null ? 5 : Math.max(5, delay));
                        log.warn("治理日志递送失败，将重试：group={}, channel={}", feed.group, feed.channel, e);
                        break;
                    }
                    transactions.executeWithoutResult(status -> {
                        if (db.update("DELETE FROM governance_audit_delivery WHERE audit_id=? AND available_at=?",
                                entry.id, lease) == 1) {
                            db.update("UPDATE governance_feed SET cursor_id=GREATEST(cursor_id,?) WHERE group_id=? AND channel_id=?",
                                    entry.id, feed.group, feed.channel);
                        }
                    });
                }
            } catch (RuntimeException e) {
                log.warn("治理日志递送失败，将重试：group={}, channel={}", feed.group, feed.channel, e);
            }
        }
    }

    private List<Delivery> pending(Feed feed) {
        return db.query("SELECT a.rid,a.userId,a.action,a.reason,a.modelReply,d.available_at"
                        + " FROM governance_audit_delivery d JOIN auditlog a ON a.rid=d.audit_id"
                        + " WHERE d.group_id=? AND d.channel_id=? ORDER BY d.audit_id LIMIT 30",
                (rs, row) -> new Delivery(read(rs, row), rs.getLong("available_at")), feed.group, feed.channel);
    }

    private void retry(long id, long lease, int seconds) {
        db.update("UPDATE governance_audit_delivery SET available_at=? WHERE audit_id=? AND available_at=?",
                now() + seconds, id, lease);
    }

    Entry entry(long group, long id) {
        var entries = db.query("SELECT rid,userId,action,reason,modelReply FROM auditlog WHERE groupId=? AND rid=?",
                this::read, Long.toString(group), id);
        return entries.isEmpty() ? null : entries.get(0);
    }

    private Entry read(ResultSet rs, int row) throws SQLException {
        return new Entry(rs.getLong("rid"), rs.getString("userId"), rs.getString("action"),
                rs.getString("reason"), rs.getString("modelReply"));
    }

    private record Feed(long group, long channel, long cursor) {}
    private record Delivery(Entry entry, long available) {}
    record Entry(long id, String user, String action, String reason, String sanction) {}

    private static long now() { return Instant.now().getEpochSecond(); }
}
