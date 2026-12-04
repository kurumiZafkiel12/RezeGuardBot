package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

@Slf4j
@Service
public class GovernanceFeed {
    private final JdbcTemplate db;
    private final TaskScheduler scheduler;

    public GovernanceFeed(JdbcTemplate db, TaskScheduler scheduler) {
        this.db = db;
        this.scheduler = scheduler;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS governance_feed (group_id BIGINT PRIMARY KEY,"
                + " channel_id BIGINT NOT NULL, cursor_id BIGINT NOT NULL) ENGINE=InnoDB");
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
        if (channel == null) {
            db.update("DELETE FROM governance_feed WHERE group_id=?", group);
            return;
        }
        db.update("INSERT INTO governance_feed(group_id,channel_id,cursor_id)"
                + " SELECT ?,?,COALESCE(MAX(rid),0) FROM auditlog WHERE groupId=?"
                + " ON DUPLICATE KEY UPDATE cursor_id=IF(channel_id=VALUES(channel_id),cursor_id,VALUES(cursor_id)),"
                + " channel_id=VALUES(channel_id)", group, channel, Long.toString(group));
    }

    public Long channel(long group) {
        var channels = db.queryForList("SELECT channel_id FROM governance_feed WHERE group_id=?", Long.class, group);
        return channels.isEmpty() ? null : channels.get(0);
    }

    synchronized void deliver(AbsSender sender) {
        List<Feed> feeds = db.query("SELECT group_id,channel_id,cursor_id FROM governance_feed",
                (rs, row) -> new Feed(rs.getLong(1), rs.getLong(2), rs.getLong(3)));
        for (Feed feed : feeds) {
            try {
                long cursor = feed.cursor;
                for (Entry entry : pending(feed.group, cursor)) {
                    SendMessage message = SendMessage.builder().chatId(Long.toString(feed.channel))
                            .text("群管审计 #" + entry.id + " · 群 " + feed.group + "\n" + entry.action
                                    + (entry.user == null ? "" : " · 成员 " + entry.user)
                                    + (entry.reason == null ? "" : "\n" + entry.reason)).build();
                    if (entry.sanction != null && entry.sanction.matches("sanction:[0-9a-f]{32}:[mb]")) {
                        message.setReplyMarkup(GovernanceCallbacks.buttons(List.of(
                                GovernanceCallbacks.callback("↩️ 撤销处罚", "gov:u:" + feed.group + ":" + entry.id))));
                    }
                    if (sender.execute(message) == null) break;
                    if (db.update("UPDATE governance_feed SET cursor_id=? WHERE group_id=? AND channel_id=? AND cursor_id=?",
                            entry.id, feed.group, feed.channel, cursor) != 1) break;
                    cursor = entry.id;
                }
            } catch (TelegramApiException | RuntimeException e) {
                log.warn("治理日志递送失败，将重试：group={}, channel={}", feed.group, feed.channel, e);
            }
        }
    }

    List<Entry> pending(long group, long cursor) {
        // Bind the numeric group ID as a string. The legacy auditlog column supplies its own collation.
        return db.query("SELECT rid,userId,action,reason,modelReply FROM auditlog"
                + " WHERE groupId=? AND rid>? ORDER BY rid LIMIT 30", this::read, Long.toString(group), cursor);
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
    record Entry(long id, String user, String action, String reason, String sanction) {}
}
