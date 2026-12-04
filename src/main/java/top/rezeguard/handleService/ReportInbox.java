package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import top.rezeguard.entity.GroupInfo;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.TimerDelete;

import java.time.Instant;
import java.time.LocalDate;
import java.util.stream.IntStream;
import java.util.List;
import java.util.Locale;

@Slf4j
@Service
public class ReportInbox {
    private final JdbcTemplate db;
    private final GroupInfoService groups;
    private final AuditLogService audit;
    private final TimerDelete timer;
    @Autowired private ReportAlerts alerts;
    @Autowired private AdminActionAlerts adminAlerts;
    private final Object[] decisionLocks = IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();
    private LocalDate lastCleanup;

    public ReportInbox(JdbcTemplate db, GroupInfoService groups, AuditLogService audit, TimerDelete timer) {
        this.db = db;
        this.groups = groups;
        this.audit = audit;
        this.timer = timer;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS moderator_report (id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + " group_id BIGINT NOT NULL, message_id INT NOT NULL, target_id BIGINT, state VARCHAR(16) NOT NULL,"
                + " created_at BIGINT NOT NULL, actor BIGINT, updated_at BIGINT,"
                + " UNIQUE KEY report_message(group_id,message_id), KEY report_queue(group_id,state,id)) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS moderator_report_vote (report_id BIGINT NOT NULL, reporter BIGINT NOT NULL,"
                + " reason VARCHAR(200) NOT NULL, created_at BIGINT NOT NULL, PRIMARY KEY(report_id,reporter),"
                + " KEY report_vote_rate(reporter, created_at), CONSTRAINT moderator_report_vote_parent"
                + " FOREIGN KEY(report_id) REFERENCES moderator_report(id) ON DELETE CASCADE) ENGINE=InnoDB");
    }

    public boolean onGroupMessage(AbsSender sender, Message command, String botName) {
        String input = command.getText();
        if (input == null || command.getFrom() == null) return false;
        String[] tokens = input.trim().split("\\s+", 2);
        boolean mention = "@admin".equalsIgnoreCase(tokens[0]) && command.getReplyToMessage() != null;
        if (!mention && !"/report".equalsIgnoreCase(tokens[0])
                && !("/report@" + botName).equalsIgnoreCase(tokens[0])) return false;
        long group = command.getChatId(), reporter = command.getFrom().getId();
        GroupInfo settings = groups.selAllByGroupId(Long.toString(group));
        Message target = command.getReplyToMessage();
        String response;
        if (settings == null || !"open".equals(settings.getReportflag())) {
            response = "本群尚未启用成员举报。";
        } else if (target == null || command.getSenderChat() != null
                || (target.getFrom() != null && reporter == target.getFrom().getId() && target.getSenderChat() == null)) {
            response = "请以个人身份回复需要举报的其他成员消息，再发送 /report。";
        } else {
            response = submit(sender, group, reporter, target, tokens.length == 2 ? tokens[1] : "");
        }
        SendMessage notice = SendMessage.builder().chatId(Long.toString(group)).text(response)
                .replyToMessageId(command.getMessageId()).allowSendingWithoutReply(true).build();
        if (Boolean.TRUE.equals(command.getIsTopicMessage())) notice.setMessageThreadId(command.getMessageThreadId());
        timer.sendTimedMessage(sender, notice, 15);
        return true;
    }

    private String submit(AbsSender sender, long group, long reporter, Message target, String reason) {
        Submission submission;
        synchronized (this) {
            submission = save(group, reporter, target, reason);
        }
        if (submission.notifyId != null && alerts != null) alerts.send(sender, group, submission.notifyId, target);
        return submission.message;
    }

    private Submission save(long group, long reporter, Message target, String reason) {
        long now = now();
        LocalDate today = LocalDate.now();
        if (!today.equals(lastCleanup)) {
            db.update("DELETE FROM moderator_report WHERE created_at<?", now - 30 * 86400L);
            lastCleanup = today;
        }
        Integer recent = db.queryForObject("SELECT COUNT(*) FROM moderator_report_vote WHERE reporter=? AND created_at>=?",
                Integer.class, reporter, now - 60);
        if (recent != null && recent >= 3) return new Submission("举报太频繁，请稍后再试。", null);
        Long targetId = target.getSenderChat() != null ? target.getSenderChat().getId()
                : target.getFrom() == null ? null : target.getFrom().getId();
        db.update("INSERT INTO moderator_report(group_id,message_id,target_id,state,created_at)"
                + " VALUES(?,?,?,'pending',?) ON DUPLICATE KEY UPDATE id=id", group, target.getMessageId(), targetId, now);
        Report entry = findByMessage(group, target.getMessageId());
        if (!"pending".equals(entry.state)) return new Submission("该消息的举报已经进入处理流程。", null);
        String bounded = reason.codePoints().limit(200).collect(StringBuilder::new, StringBuilder::appendCodePoint,
                StringBuilder::append).toString();
        int added = db.update("INSERT IGNORE INTO moderator_report_vote(report_id,reporter,reason,created_at)"
                + " SELECT id,?,?,? FROM moderator_report WHERE id=? AND state='pending'", reporter, bounded, now, entry.id);
        if (added == 0) return new Submission("你已经举报过，或该举报已进入处理流程。", null);
        audit.record(Long.toString(group), Long.toString(reporter), "REPORT_SUBMITTED",
                "举报 #" + entry.id, null, target.getMessageId());
        return new Submission("已提交举报 #" + entry.id + "，等待管理员处理。",
                alerts != null && count(entry.id) == 1 ? entry.id : null);
    }

    private record Submission(String message, Long notifyId) {}

    private Report findByMessage(long group, int message) {
        return db.queryForObject("SELECT id,message_id,target_id,state,actor FROM moderator_report"
                + " WHERE group_id=? AND message_id=?", this::read, group, message);
    }

    public List<Report> list(long group, boolean closed, long before) {
        String statuses = closed ? "('deleted','missing','dismissed','muted','banned')" : "('pending','deleting')";
        return db.query("SELECT id,message_id,target_id,state,actor FROM moderator_report WHERE group_id=?"
                + " AND id<? AND state IN " + statuses + " ORDER BY id DESC LIMIT 9", this::read, group, before);
    }

    public Report find(long group, long id) {
        List<Report> rows = db.query("SELECT id,message_id,target_id,state,actor FROM moderator_report"
                + " WHERE group_id=? AND id=?", this::read, group, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    Report linkedMessage(long group, int message) {
        List<Report> rows = db.query("SELECT id,message_id,target_id,state,actor FROM moderator_report"
                + " WHERE group_id=? AND message_id=?", this::read, group, message);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<String> reasons(long reportId) {
        return db.queryForList("SELECT reason FROM moderator_report_vote WHERE report_id=?"
                + " ORDER BY created_at,reporter LIMIT 5", String.class, reportId);
    }

    public int count(long reportId) {
        Integer count = db.queryForObject("SELECT COUNT(*) FROM moderator_report_vote WHERE report_id=?", Integer.class, reportId);
        return count == null ? 0 : count;
    }

    public String decide(AbsSender sender, long group, long id, long actor, boolean delete) {
        synchronized (decisionLocks[Math.floorMod(Long.hashCode(id), decisionLocks.length)]) {
            return decideLocked(sender, group, id, actor, delete);
        }
    }

    String decideSanction(AbsSender sender, long group, long id, long actor, boolean mute,
                          ManagedSanctions sanctions, top.rezeguard.utils.CheckUser users) throws TelegramApiException {
        synchronized (decisionLocks[Math.floorMod(Long.hashCode(id), decisionLocks.length)]) {
            Report report = find(group, id);
            if (report == null || !"pending".equals(report.state)) return "找不到待处理的举报。";
            String source = Long.toString(group);
            if (report.target == null || report.target <= 0 || report.target == actor
                    || users.isLiveGroupAdministrator(sender, source, report.target)) return "该目标无法处置。";
            Integer until = mute ? Math.toIntExact(now() + 3600) : null;
            if (!sanctions.apply(sender, source, report.target, mute, until, mute ? "REPORT_MUTE" : "REPORT_BAN",
                    "举报 #" + id + " · 操作者 " + actor, report.message)) return "Telegram 未确认处置，可重试。";
            if (!mute && adminAlerts != null) adminAlerts.confirmed(group, actor, report.target);
            String state = mute ? "muted" : "banned";
            if (db.update("UPDATE moderator_report SET state=?,actor=?,updated_at=? WHERE group_id=? AND id=? AND state='pending'",
                    state, actor, now(), group, id) != 1) return "该举报已被更新。";
            String result = label(state);
            audit.record(source, Long.toString(actor), "REPORT_DECIDED", "#" + id + " " + result, null, report.message);
            notifyReporters(sender, id, result);
            return result;
        }
    }

    private String decideLocked(AbsSender sender, long group, long id, long actor, boolean delete) {
        Report report = find(group, id);
        if (report == null) return "找不到该举报。";
        if (!"pending".equals(report.state) && !"deleting".equals(report.state)) return "该举报已处理。";
        if (!delete && "deleting".equals(report.state)) return "删除结果待确认，请先重试删除。";
        String state = "dismissed";
        if (delete) {
            if ("pending".equals(report.state) && db.update("UPDATE moderator_report SET state='deleting',actor=?,updated_at=?"
                    + " WHERE group_id=? AND id=? AND state='pending'", actor, now(), group, id) != 1) {
                return "该举报已被更新，请重新打开。";
            }
            try {
                if (!Boolean.TRUE.equals(sender.execute(new DeleteMessage(Long.toString(group), report.message)))) {
                    return "Telegram 未确认删除，可重新尝试。";
                }
                state = "deleted";
            } catch (TelegramApiRequestException e) {
                if (!alreadyAbsent(e.getErrorCode(), e.getApiResponse())) {
                    if (Integer.valueOf(400).equals(e.getErrorCode()) || Integer.valueOf(403).equals(e.getErrorCode())) {
                        db.update("UPDATE moderator_report SET state='pending' WHERE group_id=? AND id=? AND state='deleting'", group, id);
                    }
                    return "Telegram 拒绝删除。请核对 Bot 权限和消息可删除时限。";
                }
                state = "missing";
            } catch (TelegramApiException e) {
                return "暂时无法确认删除结果，可重新尝试。";
            }
        }
        if (db.update("UPDATE moderator_report SET state=?,actor=?,updated_at=? WHERE group_id=? AND id=? AND state=?",
                state, actor, now(), group, id, delete ? "deleting" : "pending") != 1) return "该举报已被更新。";
        String result = label(state);
        audit.record(Long.toString(group), Long.toString(actor), "REPORT_DECIDED",
                "#" + id + " " + result, null, report.message);
        if ("deleted".equals(state)) {
            audit.record(Long.toString(group), report.target == null ? null : report.target.toString(), "REPORT_DELETE",
                    "举报 #" + id + " · 操作者 " + actor, null, report.message);
        }
        notifyReporters(sender, id, result);
        return result;
    }

    public List<String> mine(long user) {
        return db.query("SELECT r.id,r.state FROM moderator_report r JOIN moderator_report_vote v ON r.id=v.report_id"
                        + " WHERE v.reporter=? ORDER BY v.created_at DESC,r.id DESC LIMIT 10",
                (rs, row) -> "#" + rs.getLong(1) + " · " + label(rs.getString(2)), user);
    }

    private void notifyReporters(AbsSender sender, long id, String result) {
        for (Long user : db.queryForList("SELECT reporter FROM moderator_report_vote WHERE report_id=? ORDER BY created_at LIMIT 25",
                Long.class, id)) {
            try {
                sender.execute(SendMessage.builder().chatId(user.toString()).text("举报 #" + id + " · " + result).build());
            } catch (TelegramApiException e) {
                log.debug("举报状态可通过私聊 /myreports 查询，私信推送不可用：report={}", id);
            }
        }
    }

    public static String label(String state) {
        switch (state) {
            case "deleting": return "删除待确认";
            case "deleted": return "目标消息已删除";
            case "missing": return "目标消息已不存在";
            case "dismissed": return "管理员已驳回";
            case "muted": return "目标成员已禁言 1 小时";
            case "banned": return "目标成员已封禁";
            default: return "待处理";
        }
    }

    static boolean alreadyAbsent(Integer code, String text) {
        return Integer.valueOf(400).equals(code) && text != null
                && text.toLowerCase(Locale.ROOT).contains("message to delete not found");
    }

    private Report read(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Report(rs.getLong("id"), rs.getInt("message_id"), rs.getObject("target_id", Long.class),
                rs.getString("state"), rs.getObject("actor", Long.class));
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    public static final class Report {
        public final long id;
        public final int message;
        public final Long target;
        public final String state;
        public final Long actor;

        Report(long id, int message, Long target, String state, Long actor) {
            this.id = id;
            this.message = message;
            this.target = target;
            this.state = state;
            this.actor = actor;
        }
    }
}
