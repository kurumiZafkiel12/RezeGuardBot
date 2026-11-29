package top.rezeguard.sqlService;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Repository
public class HighDefenseVerificationStore {
    private static final String GROUP_MATCH = "g.groupId=CAST(v.group_id AS CHAR CHARACTER SET utf8mb4) COLLATE utf8mb4_general_ci";
    private final JdbcTemplate db;

    public HighDefenseVerificationStore(JdbcTemplate db) {
        this.db = db;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS high_defense_verification ("
                + "group_id BIGINT NOT NULL, user_id BIGINT NOT NULL, joined_at BIGINT NOT NULL,"
                + "state VARCHAR(12) NOT NULL, mute_until INT NOT NULL DEFAULT 0,"
                + "challenge_until BIGINT NOT NULL DEFAULT 0, attempts INT NOT NULL DEFAULT 0,"
                + "answer VARCHAR(16), image BLOB, private_message INT, notice_message INT, followup_message INT,"
                + "retry_at BIGINT NOT NULL DEFAULT 0,"
                + "PRIMARY KEY(group_id,user_id), KEY high_defense_retry(state,retry_at),"
                + "KEY high_defense_reply(user_id,private_message)) ENGINE=InnoDB");
    }

    public void reconcileDisabledGroups(long now) {
        db.update("UPDATE high_defense_verification v LEFT JOIN groupinfo g ON " + GROUP_MATCH
                + " SET v.state='cancel',v.retry_at=?,v.image=NULL,v.answer=NULL "
                + "WHERE v.state='pending' AND (g.groupId IS NULL OR g.intoGroupCheckFlag<>'open' OR g.captchaMode<>'highDefense')",
                now);
    }

    public Map<String, Integer> activeCounts(long groupId) {
        return db.query("SELECT state, COUNT(*) FROM high_defense_verification "
                        + "WHERE group_id=? AND state IN ('pending','release','cancel') GROUP BY state",
                rs -> {
                    Map<String, Integer> counts = new HashMap<>();
                    while (rs.next()) counts.put(rs.getString(1), rs.getInt(2));
                    return counts;
                }, groupId);
    }

    public Session find(long groupId, long userId) {
        List<Session> rows = db.query("SELECT * FROM high_defense_verification WHERE group_id=? AND user_id=?",
                (rs, index) -> {
                    Session session = new Session();
                    session.joinedAt = rs.getLong("joined_at");
                    session.state = rs.getString("state");
                    session.muteUntil = rs.getInt("mute_until");
                    session.challengeUntil = rs.getLong("challenge_until");
                    session.attempts = rs.getInt("attempts");
                    session.answer = rs.getString("answer");
                    session.image = rs.getBytes("image");
                    session.privateMessage = rs.getInt("private_message");
                    session.notice = rs.getInt("notice_message");
                    session.followup = rs.getInt("followup_message");
                    return session;
                }, groupId, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<Long> pendingGroups(long userId) {
        return db.queryForList("SELECT v.group_id FROM high_defense_verification v "
                        + "JOIN groupinfo g ON " + GROUP_MATCH + " "
                        + "WHERE v.user_id=? AND v.state='pending' AND g.intoGroupCheckFlag='open' "
                        + "AND g.captchaMode='highDefense' ORDER BY v.joined_at DESC LIMIT 5", Long.class, userId);
    }

    public void begin(long groupId, long userId, long joinedAt) {
        db.update("INSERT INTO high_defense_verification(group_id,user_id,joined_at,state) VALUES(?,?,?,'pending') "
                + "ON DUPLICATE KEY UPDATE joined_at=?,state='pending',mute_until=0,challenge_until=0,"
                + "attempts=0,answer=NULL,image=NULL,private_message=NULL,notice_message=NULL,followup_message=NULL,retry_at=0",
                groupId, userId, joinedAt, joinedAt);
    }

    public void leave(long groupId, long userId, long eventAt) {
        db.update("UPDATE high_defense_verification SET state='left',joined_at=?,image=NULL,answer=NULL "
                + "WHERE group_id=? AND user_id=? AND joined_at<=?", eventAt, groupId, userId, eventAt);
    }

    public boolean setMute(long groupId, long userId, int until) {
        return db.update("UPDATE high_defense_verification SET mute_until=? WHERE group_id=? AND user_id=? AND state='pending'",
                until, groupId, userId) > 0;
    }

    public void challenge(long groupId, long userId, String answer, byte[] image, long until) {
        db.update("UPDATE high_defense_verification SET answer=?,image=?,challenge_until=?,attempts=0,private_message=NULL "
                + "WHERE group_id=? AND user_id=? AND state='pending'", answer, image, until, groupId, userId);
    }

    public void trackPrivate(long groupId, long userId, int messageId) {
        db.update("UPDATE high_defense_verification SET private_message=? WHERE group_id=? AND user_id=? AND state='pending'",
                messageId, groupId, userId);
    }

    public void trackNotice(long groupId, long userId, int messageId) {
        db.update("UPDATE high_defense_verification SET notice_message=? WHERE group_id=? AND user_id=? AND state='pending'",
                messageId, groupId, userId);
    }

    public boolean updateProgress(long groupId, long userId, int messageId, String answer, int attempts) {
        return db.update("UPDATE high_defense_verification SET answer=?,attempts=? "
                        + "WHERE group_id=? AND user_id=? AND private_message=? AND state='pending'",
                answer, attempts, groupId, userId, messageId) > 0;
    }

    public boolean queueRelease(long groupId, long userId, long retryAt) {
        return db.update("UPDATE high_defense_verification SET state='release',retry_at=?,image=NULL,answer=NULL "
                + "WHERE group_id=? AND user_id=? AND state='pending'", retryAt, groupId, userId) > 0;
    }

    public void deferRelease(long groupId, long userId, long retryAt) {
        db.update("UPDATE high_defense_verification SET retry_at=? WHERE group_id=? AND user_id=? "
                + "AND state IN ('release','cancel')", retryAt, groupId, userId);
    }

    public void cancelGroup(long groupId, long now) {
        db.update("UPDATE high_defense_verification SET state='cancel',retry_at=?,image=NULL,answer=NULL "
                + "WHERE group_id=? AND state='pending'", now, groupId);
    }

    public List<long[]> due(long now) {
        return db.query("SELECT group_id,user_id FROM high_defense_verification "
                        + "WHERE state IN ('release','cancel') AND retry_at<=? ORDER BY retry_at LIMIT 25",
                (rs, index) -> new long[]{rs.getLong(1), rs.getLong(2)}, now);
    }

    public void complete(long groupId, long userId) {
        db.update("UPDATE high_defense_verification SET state=IF(state='cancel','cancelled','done'),mute_until=0 "
                + "WHERE group_id=? AND user_id=? AND state IN ('release','cancel')", groupId, userId);
    }

    public static class Session {
        public long joinedAt;
        public String state;
        public int muteUntil;
        public long challengeUntil;
        public int attempts;
        public String answer;
        public byte[] image;
        public int privateMessage;
        public int notice;
        public int followup;
    }
}