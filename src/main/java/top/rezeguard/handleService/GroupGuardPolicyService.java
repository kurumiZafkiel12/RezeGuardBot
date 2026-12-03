package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.MessageEntity;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.ManagementMenu;
import top.rezeguard.utils.TimerDelete;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Group content locks, newcomer anti-ad cooldown, and per-group trusted user whitelist.
 */
@Slf4j
@Service
public class GroupGuardPolicyService {
    private static final Pattern LINK_PATTERN = Pattern.compile(
            "(?i)(https?://|t\\.me/|telegram\\.me/|www\\.)\\S+");

    private final JdbcTemplate db;
    private final BotRecordService botRecordService;
    private final AuditLogService audit;
    private final CheckUser checkUser;
    private final TimerDelete timerDelete;
    @Autowired private ModerationDryRun dryRun;

    public GroupGuardPolicyService(JdbcTemplate db, BotRecordService botRecordService,
                                   AuditLogService audit, CheckUser checkUser, TimerDelete timerDelete) {
        this.db = db;
        this.botRecordService = botRecordService;
        this.audit = audit;
        this.checkUser = checkUser;
        this.timerDelete = timerDelete;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS group_content_locks ("
                + "group_id BIGINT PRIMARY KEY, "
                + "lock_links BOOLEAN NOT NULL DEFAULT FALSE, "
                + "lock_forwards BOOLEAN NOT NULL DEFAULT FALSE, "
                + "lock_stickers BOOLEAN NOT NULL DEFAULT FALSE, "
                + "lock_voice BOOLEAN NOT NULL DEFAULT FALSE, "
                + "newcomer_cooldown_minutes INT NOT NULL DEFAULT 0"
                + ") ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS group_trusted_users ("
                + "group_id BIGINT NOT NULL, "
                + "user_id BIGINT NOT NULL, "
                + "added_by BIGINT NOT NULL, "
                + "created_at BIGINT NOT NULL, "
                + "PRIMARY KEY(group_id, user_id)"
                + ") ENGINE=InnoDB");
    }

    public LockPolicy getPolicy(String groupId) {
        List<LockPolicy> rows = db.query(
                "SELECT lock_links, lock_forwards, lock_stickers, lock_voice, newcomer_cooldown_minutes "
                        + "FROM group_content_locks WHERE group_id=?",
                (rs, row) -> new LockPolicy(
                        rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3),
                        rs.getBoolean(4), rs.getInt(5)),
                Long.parseLong(groupId));
        return rows.isEmpty() ? LockPolicy.defaults() : rows.get(0);
    }

    public void savePolicy(String groupId, long actor, LockPolicy policy) {
        int cooldown = Math.max(0, Math.min(1440, policy.newcomerCooldownMinutes));
        db.update("INSERT INTO group_content_locks(group_id, lock_links, lock_forwards, lock_stickers, lock_voice, newcomer_cooldown_minutes) "
                        + "VALUES(?,?,?,?,?,?) ON DUPLICATE KEY UPDATE "
                        + "lock_links=?, lock_forwards=?, lock_stickers=?, lock_voice=?, newcomer_cooldown_minutes=?",
                Long.parseLong(groupId),
                policy.lockLinks, policy.lockForwards, policy.lockStickers, policy.lockVoice, cooldown,
                policy.lockLinks, policy.lockForwards, policy.lockStickers, policy.lockVoice, cooldown);
        audit.record(groupId, Long.toString(actor), "LOCK_SETTINGS",
                String.format("links=%s,forwards=%s,stickers=%s,voice=%s,cooldown=%dm",
                        policy.lockLinks, policy.lockForwards, policy.lockStickers, policy.lockVoice, cooldown),
                null, null);
    }

    public LockPolicy toggleLock(String groupId, long actor, String key) {
        LockPolicy current = getPolicy(groupId);
        LockPolicy updated;
        switch (key) {
            case "links":
                updated = new LockPolicy(!current.lockLinks, current.lockForwards, current.lockStickers, current.lockVoice, current.newcomerCooldownMinutes);
                break;
            case "forwards":
                updated = new LockPolicy(current.lockLinks, !current.lockForwards, current.lockStickers, current.lockVoice, current.newcomerCooldownMinutes);
                break;
            case "stickers":
                updated = new LockPolicy(current.lockLinks, current.lockForwards, !current.lockStickers, current.lockVoice, current.newcomerCooldownMinutes);
                break;
            case "voice":
                updated = new LockPolicy(current.lockLinks, current.lockForwards, current.lockStickers, !current.lockVoice, current.newcomerCooldownMinutes);
                break;
            case "cooldown":
                int next = nextCooldown(current.newcomerCooldownMinutes);
                updated = new LockPolicy(current.lockLinks, current.lockForwards, current.lockStickers, current.lockVoice, next);
                break;
            default:
                return current;
        }
        savePolicy(groupId, actor, updated);
        return updated;
    }

    static int nextCooldown(int current) {
        if (current <= 0) return 10;
        if (current < 30) return 30;
        if (current < 60) return 60;
        return 0;
    }

    public boolean isTrusted(String groupId, long userId) {
        Integer count = db.queryForObject(
                "SELECT COUNT(*) FROM group_trusted_users WHERE group_id=? AND user_id=?",
                Integer.class, Long.parseLong(groupId), userId);
        return count != null && count > 0;
    }

    public boolean trustUser(String groupId, long userId, long actor) {
        int rows = db.update(
                "INSERT IGNORE INTO group_trusted_users(group_id, user_id, added_by, created_at) VALUES(?,?,?,?)",
                Long.parseLong(groupId), userId, actor, System.currentTimeMillis() / 1000L);
        if (rows > 0) {
            audit.record(groupId, Long.toString(userId), "TRUST_ADDED", "加入群内信任白名单(操作人:" + actor + ")", null, null);
        }
        return rows > 0;
    }

    public boolean untrustUser(String groupId, long userId, long actor) {
        int rows = db.update(
                "DELETE FROM group_trusted_users WHERE group_id=? AND user_id=?",
                Long.parseLong(groupId), userId);
        if (rows > 0) {
            audit.record(groupId, Long.toString(userId), "TRUST_REMOVED", "移出群内信任白名单(操作人:" + actor + ")", null, null);
        }
        return rows > 0;
    }

    public List<Long> listTrustedUsers(String groupId) {
        return db.queryForList(
                "SELECT user_id FROM group_trusted_users WHERE group_id=? ORDER BY created_at DESC LIMIT 50",
                Long.class, Long.parseLong(groupId));
    }

    /**
     * Checks content locks and newcomer cooldown. Returns true when a deletion is performed or simulated.
     */
    public boolean checkAndEnforce(AbsSender sender, Update update) throws TelegramApiException {
        Message message = update.getMessage();
        if (message == null || message.getFrom() == null) return false;
        String groupId = message.getChatId().toString();
        long userId = message.getFrom().getId();

        LockPolicy policy = getPolicy(groupId);
        if (!policy.hasAnyRule()) return false;
        if (checkUser.isGroupAdmin(sender, update) || isTrusted(groupId, userId)) return false;

        String violation = detectViolation(message, policy, groupId, userId);
        if (violation == null) return false;
        if (dryRun != null && dryRun.preview(message, "内容锁 / 新人保护 · " + violation, "删除消息")) return true;

        try {
            if (!Boolean.TRUE.equals(sender.execute(new DeleteMessage(groupId, message.getMessageId())))) return false;
        } catch (TelegramApiException e) {
            log.warn("Failed to delete locked message: groupId={}, messageId={}", groupId, message.getMessageId(), e);
            return false;
        }
        audit.record(groupId, Long.toString(userId), "LOCK_DELETE", violation, null, message.getMessageId());

        String name = ManagementMenu.escape(message.getFrom().getFirstName());
        SendMessage notice = SendMessage.builder()
                .chatId(groupId)
                .parseMode("HTML")
                .text("🛡️ <a href=\"tg://user?id=" + userId + "\">" + name + "</a>，" + violation)
                .build();
        if (Boolean.TRUE.equals(message.getIsTopicMessage())) {
            notice.setMessageThreadId(message.getMessageThreadId());
        }
        timerDelete.sendTimedMessage(sender, notice, 10);
        return true;
    }

    private String detectViolation(Message message, LockPolicy policy, String groupId, long userId) {
        if (policy.lockForwards && isForwarded(message)) {
            return "本群已开启「禁止转发消息」。";
        }
        if (policy.lockStickers && (message.hasSticker() || message.hasAnimation())) {
            return "本群已开启「禁止贴纸与 GIF」。";
        }
        if (policy.lockVoice && (message.hasVoice() || message.hasVideoNote())) {
            return "本群已开启「禁止语音与视频笔记」。";
        }
        if (policy.lockLinks && containsLink(message)) {
            return "本群已开启「禁止发送链接」。";
        }
        if (policy.newcomerCooldownMinutes > 0 && isInNewcomerCooldown(groupId, userId, policy.newcomerCooldownMinutes)) {
            if (isForwarded(message) || containsLink(message)
                    || message.hasPhoto() || message.hasVideo() || message.hasDocument() || message.hasAnimation()) {
                return "新成员入群 " + policy.newcomerCooldownMinutes + " 分钟内暂不支持发送链接、转发或媒体内容。";
            }
        }
        return null;
    }

    private boolean isInNewcomerCooldown(String groupId, long userId, int minutes) {
        BotRecord record = botRecordService.selBotRecordByGidAndUid(groupId, Long.toString(userId));
        if (record == null || !StringUtils.hasText(record.getJointimestamp())) {
            return false;
        }
        try {
            long rawTs = Long.parseLong(record.getJointimestamp().trim());
            long joinMillis = rawTs < 100_000_000_000L ? rawTs * 1000L : rawTs;
            long elapsedMillis = System.currentTimeMillis() - joinMillis;
            return elapsedMillis >= 0 && elapsedMillis < minutes * 60_000L;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static boolean isForwarded(Message message) {
        return message.getForwardOrigin() != null || message.getForwardDate() != null
                || message.getForwardFrom() != null || message.getForwardFromChat() != null;
    }

    static boolean containsLink(Message message) {
        String text = message.hasText() ? message.getText() : message.getCaption();
        if (StringUtils.hasText(text) && LINK_PATTERN.matcher(text).find()) {
            return true;
        }
        List<MessageEntity> entities = message.hasText() ? message.getEntities() : message.getCaptionEntities();
        if (entities != null) {
            for (MessageEntity entity : entities) {
                if ("url".equals(entity.getType()) || "text_link".equals(entity.getType())) {
                    return true;
                }
            }
        }
        return false;
    }

    public static class LockPolicy {
        public final boolean lockLinks;
        public final boolean lockForwards;
        public final boolean lockStickers;
        public final boolean lockVoice;
        public final int newcomerCooldownMinutes;

        public LockPolicy(boolean lockLinks, boolean lockForwards, boolean lockStickers,
                          boolean lockVoice, int newcomerCooldownMinutes) {
            this.lockLinks = lockLinks;
            this.lockForwards = lockForwards;
            this.lockStickers = lockStickers;
            this.lockVoice = lockVoice;
            this.newcomerCooldownMinutes = newcomerCooldownMinutes;
        }

        public static LockPolicy defaults() {
            return new LockPolicy(false, false, false, false, 0);
        }

        public boolean hasAnyRule() {
            return lockLinks || lockForwards || lockStickers || lockVoice || newcomerCooldownMinutes > 0;
        }
    }
}
