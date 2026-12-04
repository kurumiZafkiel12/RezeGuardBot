package top.rezeguard.handleService;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;

@Service
public class PunishmentReview {
    public static final int PAGE_SIZE = 8;

    private static final String ACTIONS = "('AI_TEXT_DELETE','AI_MEDIA_DELETE','AI_VIOLATION_LIMIT',"
            + "'FLOOD_PUNISH','RAID_JOIN_RESTRICT','CAS_JOIN_BLOCK','GLOBALBAN_JOIN_BLOCK','LOCK_DELETE',"
            + "'RULE_DELETE','ANTIAD_DELETE','ANTIAD_WARN','ANTIAD_MUTE','ADMIN_WARN','ADMIN_WARN_LIMIT',"
            + "'ADMIN_BAN','ADMIN_MUTE','ADMIN_KICK','REPORT_DELETE','UNSAFE_FILE_BAN','UNSAFE_FILE_DELETE','STICKER_SET_DELETE')";
    private static final String ELIGIBLE = "a.action IN " + ACTIONS + " AND a.createTime>=?";
    private static final String SELECT = "SELECT a.rid,a.userId,a.action,a.reason,a.messageId,a.createTime,"
            + "r.appeal_note,r.appealed_at,r.verdict,r.reviewer,r.reviewed_at,c.outcome,c.actor,c.closed_at"
            + " FROM auditlog a LEFT JOIN punishment_review r ON r.audit_id=a.rid"
            + " LEFT JOIN punishment_correction c ON c.audit_id=r.audit_id"
            + " WHERE a.groupId=? AND " + ELIGIBLE;

    private final JdbcTemplate db;
    private final ReviewNotifications notifications;

    public PunishmentReview(JdbcTemplate db, ReviewNotifications notifications) {
        this.db = db;
        this.notifications = notifications;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS punishment_review (audit_id BIGINT PRIMARY KEY,"
                + " appeal_note VARCHAR(300), appealed_at TIMESTAMP NULL DEFAULT NULL, verdict VARCHAR(12),"
                + " reviewer BIGINT, reviewed_at TIMESTAMP NULL DEFAULT NULL,"
                + " CONSTRAINT punishment_review_audit FOREIGN KEY(audit_id) REFERENCES auditlog(rid) ON DELETE CASCADE)"
                + " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        db.execute("CREATE TABLE IF NOT EXISTS punishment_correction (audit_id BIGINT PRIMARY KEY,"
                + " outcome VARCHAR(16) NOT NULL, actor BIGINT NOT NULL, closed_at TIMESTAMP NOT NULL,"
                + " CONSTRAINT punishment_correction_parent FOREIGN KEY(audit_id) REFERENCES punishment_review(audit_id)"
                + " ON DELETE CASCADE) ENGINE=InnoDB");
        notifications.initialize();
    }

    enum Queue {
        APPEALS(" AND r.appealed_at IS NOT NULL AND r.verdict IS NULL"),
        CORRECTIONS(" AND r.verdict='correction' AND c.audit_id IS NULL"),
        RECENT("");

        final String filter;

        Queue(String filter) {
            this.filter = filter;
        }
    }

    List<Case> list(String group, Queue queue, long before) {
        return db.query(SELECT + " AND a.rid<?" + queue.filter + " ORDER BY a.rid DESC LIMIT ?",
                this::read, group, threshold(), before, PAGE_SIZE + 1);
    }

    public Case find(String group, long id) {
        List<Case> cases = db.query(SELECT + " AND a.rid=?", this::read, group, threshold(), id);
        return cases.isEmpty() ? null : cases.get(0);
    }

    public List<Case> mine(String group, long user) {
        return db.query(SELECT + " AND a.userId=? ORDER BY a.rid DESC LIMIT ?", this::read,
                group, threshold(), Long.toString(user), PAGE_SIZE);
    }

    public boolean appeal(String group, long id, long user, String note) {
        String target = Long.toString(user);
        String bounded = note.strip().codePoints().limit(300)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        ensure(group, id, target);
        return db.update("UPDATE punishment_review r JOIN auditlog a ON a.rid=r.audit_id"
                        + " SET r.appeal_note=?,r.appealed_at=CURRENT_TIMESTAMP"
                        + " WHERE a.groupId=? AND a.rid=? AND a.userId=? AND " + ELIGIBLE
                        + " AND r.appealed_at IS NULL AND r.verdict IS NULL",
                bounded, group, id, target, threshold()) == 1;
    }

    @Transactional
    public boolean decide(String group, long id, long actor, boolean correction, boolean expectAppeal) {
        ensure(group, id, null);
        String outcome = correction ? "correction" : "upheld";
        boolean saved = db.update("UPDATE punishment_review r JOIN auditlog a ON a.rid=r.audit_id"
                        + " SET r.verdict=?,r.reviewer=?,r.reviewed_at=CURRENT_TIMESTAMP"
                        + " WHERE a.groupId=? AND a.rid=? AND " + ELIGIBLE + " AND r.verdict IS NULL"
                        + (expectAppeal ? " AND r.appealed_at IS NOT NULL" : " AND r.appealed_at IS NULL"),
                outcome, actor, group, id, threshold()) == 1;
        if (saved && expectAppeal) notifications.enqueue(id, false, outcome);
        return saved;
    }

    @Transactional
    public boolean closeCorrection(String group, long id, long actor, boolean completed) {
        String outcome = completed ? "completed" : "no_action";
        boolean saved = db.update("INSERT IGNORE INTO punishment_correction(audit_id,outcome,actor,closed_at)"
                        + " SELECT r.audit_id,?,?,CURRENT_TIMESTAMP FROM punishment_review r JOIN auditlog a ON a.rid=r.audit_id"
                        + " WHERE a.groupId=? AND a.rid=? AND " + ELIGIBLE + " AND r.verdict='correction'",
                outcome, actor, group, id, threshold()) == 1;
        if (saved) notifications.enqueue(id, true, outcome);
        return saved;
    }

    private void ensure(String group, long id, String user) {
        String sql = "INSERT IGNORE INTO punishment_review(audit_id) SELECT a.rid FROM auditlog a"
                + " WHERE a.groupId=? AND a.rid=? AND " + ELIGIBLE;
        if (user == null) db.update(sql, group, id, threshold());
        else db.update(sql + " AND a.userId=?", group, id, threshold(), user);
    }

    private static String threshold() {
        return LocalDate.now().minusDays(30) + " 00:00:00";
    }

    private Case read(ResultSet rs, int row) throws SQLException {
        String messageId = rs.getString(5);
        Integer message = messageId != null && messageId.matches("[1-9][0-9]{0,9}") && Long.parseLong(messageId) <= Integer.MAX_VALUE
                ? Integer.valueOf(messageId) : null;
        return new Case(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), message, rs.getString(6),
                rs.getString(7), rs.getTimestamp(8) != null, rs.getString(9), rs.getObject(10, Long.class), rs.getString(11),
                rs.getString(12), rs.getObject(13, Long.class), rs.getString(14));
    }

    public static String label(String action) {
        switch (action) {
            case "AI_TEXT_DELETE": case "AI_MEDIA_DELETE": return "AI 删除消息";
            case "AI_VIOLATION_LIMIT": return "AI 违规限制";
            case "FLOOD_PUNISH": return "防刷屏处置";
            case "RAID_JOIN_RESTRICT": return "Anti-Raid 临时限制";
            case "CAS_JOIN_BLOCK": return "CAS 名单封禁";
            case "GLOBALBAN_JOIN_BLOCK": return "跨群名单封禁";
            case "LOCK_DELETE": return "内容锁删除消息";
            case "RULE_DELETE": return "文字规则删除消息";
            case "ANTIAD_DELETE": return "广告删除消息";
            case "ANTIAD_WARN": return "广告警告";
            case "ANTIAD_MUTE": return "广告禁言";
            case "ADMIN_WARN": return "管理员警告";
            case "ADMIN_WARN_LIMIT": return "警告达上限处置";
            case "ADMIN_BAN": return "管理员封禁";
            case "ADMIN_MUTE": return "管理员禁言";
            case "ADMIN_KICK": return "管理员移出成员";
            case "UNSAFE_FILE_BAN": return "高危附件封禁";
            case "UNSAFE_FILE_DELETE": return "高危附件删除";
            case "STICKER_SET_DELETE": return "拦截贴纸包";
            case "REPORT_DELETE": return "举报处理删除消息";
            default: return action;
        }
    }

    public static final class Case {
        public final long id;
        public final String user, action, reason, created, note, verdict, reviewedAt;
        public final Integer message;
        public final boolean appealed;
        public final Long reviewer, correctionActor;
        public final String correctionOutcome, correctionTime;

        public Case(long id, String user, String action, String reason, Integer message, String created, String note,
                    boolean appealed, String verdict, Long reviewer, String reviewedAt,
                    String correctionOutcome, Long correctionActor, String correctionTime) {
            this.id = id;
            this.user = user;
            this.action = action;
            this.reason = reason;
            this.message = message;
            this.created = created;
            this.note = note;
            this.appealed = appealed;
            this.verdict = verdict;
            this.reviewer = reviewer;
            this.reviewedAt = reviewedAt;
            this.correctionOutcome = correctionOutcome;
            this.correctionActor = correctionActor;
            this.correctionTime = correctionTime;
        }

        public String status() {
            if ("upheld".equals(verdict)) return "维持处置";
            if ("correction".equals(verdict)) {
                if ("completed".equals(correctionOutcome)) return "纠正已登记";
                if ("no_action".equals(correctionOutcome)) return "无需进一步处理";
                return "待纠正";
            }
            return appealed ? "申诉待复核" : "未复核";
        }
    }
}
