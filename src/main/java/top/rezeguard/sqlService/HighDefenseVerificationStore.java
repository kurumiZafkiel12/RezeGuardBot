package top.rezeguard.sqlService;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class HighDefenseVerificationStore {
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
                    session.notice = rs.getInt("notice_message");
                    session.followup = rs.getInt("followup_message");
                    return session;
                }, groupId, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Long findByReply(long userId, int messageId) {
        List<Long> groups = db.queryForList("SELECT group_id FROM high_defense_verification "
                + "WHERE user_id=? AND private_message=? AND state='pending'", Long.class, userId, messageId);
        return groups.isEmpty() ? null : groups.get(0);
    }

    public List<Long> findPrivateChallenges(long userId) {
        return db.queryForList("SELECT group_id FROM high_defense_verification "
                + "WHERE user_id=? AND private_message IS NOT NULL AND state='pending' LIMIT 2",
                Long.class, userId);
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

    public void setMute(long groupId, long userId, int until) {
        db.update("UPDATE high_defense_verification SET mute_until=? WHERE group_id=? AND user_id=?",
                until, groupId, userId);
    }

    public void challenge(long groupId, long userId, String answer, byte[] image, long until) {
        db.update("UPDATE high_defense_verification SET answer=?,image=?,challenge_until=?,attempts=0,private_message=NULL "
                + "WHERE group_id=? AND user_id=?", answer, image, until, groupId, userId);
    }

    public void trackMessage(long groupId, long userId, MessageKind kind, int messageId) {
        db.update("UPDATE high_defense_verification SET " + kind.column + "=? WHERE group_id=? AND user_id=?",
                messageId, groupId, userId);
    }

    public void wrongAnswer(long groupId, long userId) {
        db.update("UPDATE high_defense_verification SET attempts=attempts+1 WHERE group_id=? AND user_id=?",
                groupId, userId);
    }

    public void queueRelease(long groupId, long userId, long retryAt) {
        db.update("UPDATE high_defense_verification SET state='release',retry_at=?,image=NULL,answer=NULL "
                + "WHERE group_id=? AND user_id=?", retryAt, groupId, userId);
    }

    public List<long[]> due(long now) {
        return db.query("SELECT group_id,user_id FROM high_defense_verification "
                        + "WHERE state='release' AND retry_at<=? ORDER BY retry_at LIMIT 25",
                (rs, index) -> new long[]{rs.getLong(1), rs.getLong(2)}, now);
    }

    public void complete(long groupId, long userId) {
        db.update("UPDATE high_defense_verification SET state='done',mute_until=0 WHERE group_id=? AND user_id=?",
                groupId, userId);
    }

    public enum MessageKind {
        PRIVATE("private_message"), NOTICE("notice_message"), FOLLOWUP("followup_message");

        private final String column;

        MessageKind(String column) {
            this.column = column;
        }
    }

    public static class Session {
        public long joinedAt;
        public String state;
        public int muteUntil;
        public long challengeUntil;
        public int attempts;
        public String answer;
        public byte[] image;
        public int notice;
        public int followup;
    }
}