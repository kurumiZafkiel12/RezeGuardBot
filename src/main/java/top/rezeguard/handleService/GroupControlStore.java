package top.rezeguard.handleService;

import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class GroupControlStore {
    private final JdbcTemplate db;

    public GroupControlStore(JdbcTemplate db) {
        this.db = db;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS group_p0_controls (group_id BIGINT PRIMARY KEY,"
                + " file_mode VARCHAR(12) NOT NULL DEFAULT 'off', slow_seconds INT NOT NULL DEFAULT 0, slow_revision BIGINT NOT NULL DEFAULT 0) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS group_blocked_sticker_sets (group_id BIGINT NOT NULL,"
                + " set_name VARCHAR(128) NOT NULL, PRIMARY KEY(group_id,set_name)) ENGINE=InnoDB");
    }

    @Cacheable(value = "groupP0Controls", key = "#group")
    public Settings get(String group) {
        List<Settings> rows = db.query("SELECT file_mode,slow_seconds,slow_revision FROM group_p0_controls WHERE group_id=?",
                (rs, row) -> new Settings(rs.getString(1), rs.getInt(2), rs.getLong(3)), Long.parseLong(group));
        return rows.isEmpty() ? new Settings("off", 0, 0) : rows.get(0);
    }

    @CacheEvict(value = "groupP0Controls", key = "#group")
    public void setFiles(String group, String mode) {
        if (!List.of("off", "delete", "ban").contains(mode)) throw new IllegalArgumentException("无效附件策略");
        db.update("INSERT INTO group_p0_controls(group_id,file_mode) VALUES(?,?)"
                + " ON DUPLICATE KEY UPDATE file_mode=?", Long.parseLong(group), mode, mode);
    }

    @CacheEvict(value = "groupP0Controls", key = "#group")
    public void setSlow(String group, int seconds) {
        db.update("INSERT INTO group_p0_controls(group_id,slow_seconds) VALUES(?,?)"
                + " ON DUPLICATE KEY UPDATE slow_revision=IF(slow_seconds<>?,slow_revision+1,slow_revision),slow_seconds=?", Long.parseLong(group), seconds, seconds, seconds);
    }

    public boolean hasSticker(String group, String name) {
        Integer count = db.queryForObject("SELECT COUNT(*) FROM group_blocked_sticker_sets WHERE group_id=? AND set_name=?",
                Integer.class, Long.parseLong(group), name);
        return count != null && count > 0;
    }

    public boolean setSticker(String group, String name, boolean blocked) {
        return db.update(blocked
                        ? "INSERT IGNORE INTO group_blocked_sticker_sets(group_id,set_name) VALUES(?,?)"
                        : "DELETE FROM group_blocked_sticker_sets WHERE group_id=? AND set_name=?",
                Long.parseLong(group), name) > 0;
    }

    public static final class Settings implements java.io.Serializable {
        public final String fileMode;
        public final int slowSeconds;
        public final long slowRevision;

        public Settings(String fileMode, int slowSeconds, long slowRevision) {
            this.fileMode = fileMode;
            this.slowSeconds = slowSeconds;
            this.slowRevision = slowRevision;
        }
    }
}
