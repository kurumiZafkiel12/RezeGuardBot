package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.groupadministration.BanChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.UnbanChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.ManagementMenu;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Day-to-day group admin commands (accessible to group owner, anonymous admins, and regular admins):
 * /warn, /unwarn, /warns, /purge, /trust, /untrust, /trustlist.
 */
@Slf4j
@Service
public class AdminModerationCommands {
    private static final int MAX_PURGE_SPAN = 100;
    private static final long DEFAULT_MUTE_SECONDS = 3600L;

    private final JdbcTemplate db;
    private final AuditLogService audit;
    private final CheckUser checkUser;
    private final TimerDelete timerDelete;
    private final RestrictOrUnrestrictUser restrictUser;
    private final GroupGuardPolicyService guardPolicy;

    public AdminModerationCommands(JdbcTemplate db, AuditLogService audit, CheckUser checkUser,
                                   TimerDelete timerDelete, RestrictOrUnrestrictUser restrictUser,
                                   GroupGuardPolicyService guardPolicy) {
        this.db = db;
        this.audit = audit;
        this.checkUser = checkUser;
        this.timerDelete = timerDelete;
        this.restrictUser = restrictUser;
        this.guardPolicy = guardPolicy;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS group_user_warnings ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "group_id BIGINT NOT NULL, "
                + "user_id BIGINT NOT NULL, "
                + "actor_id BIGINT NOT NULL, "
                + "reason VARCHAR(200) NOT NULL, "
                + "created_at BIGINT NOT NULL, "
                + "expires_at BIGINT NOT NULL, "
                + "KEY idx_warn_group_user(group_id, user_id, expires_at)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        db.execute("CREATE TABLE IF NOT EXISTS group_warn_settings ("
                + "group_id BIGINT PRIMARY KEY, "
                + "warn_limit INT NOT NULL DEFAULT 3, "
                + "warn_action VARCHAR(16) NOT NULL DEFAULT 'mute', "
                + "expire_days INT NOT NULL DEFAULT 30"
                + ") ENGINE=InnoDB");
    }

    public WarnSettings getWarnSettings(String groupId) {
        List<WarnSettings> rows = db.query(
                "SELECT warn_limit, warn_action, expire_days FROM group_warn_settings WHERE group_id=?",
                (rs, row) -> new WarnSettings(rs.getInt(1), rs.getString(2), rs.getInt(3)),
                Long.parseLong(groupId));
        return rows.isEmpty() ? WarnSettings.defaults() : rows.get(0);
    }

    public void saveWarnSettings(String groupId, long actor, WarnSettings settings) {
        int limit = Math.max(1, Math.min(10, settings.warnLimit));
        String action = List.of("mute", "kick", "ban").contains(settings.warnAction) ? settings.warnAction : "mute";
        int days = Math.max(1, Math.min(365, settings.expireDays));
        db.update("INSERT INTO group_warn_settings(group_id, warn_limit, warn_action, expire_days) VALUES(?,?,?,?) "
                        + "ON DUPLICATE KEY UPDATE warn_limit=?, warn_action=?, expire_days=?",
                Long.parseLong(groupId), limit, action, days, limit, action, days);
        audit.record(groupId, Long.toString(actor), "WARN_SETTINGS",
                "limit=" + limit + ",action=" + action + ",expireDays=" + days, null, null);
    }

    public WarnSettings cycleWarnLimit(String groupId, long actor) {
        WarnSettings current = getWarnSettings(groupId);
        int next = current.warnLimit >= 5 ? 2 : current.warnLimit + 1;
        WarnSettings updated = new WarnSettings(next, current.warnAction, current.expireDays);
        saveWarnSettings(groupId, actor, updated);
        return updated;
    }

    public WarnSettings cycleWarnAction(String groupId, long actor) {
        WarnSettings current = getWarnSettings(groupId);
        String next = "mute".equals(current.warnAction) ? "kick"
                : "kick".equals(current.warnAction) ? "ban" : "mute";
        WarnSettings updated = new WarnSettings(current.warnLimit, next, current.expireDays);
        saveWarnSettings(groupId, actor, updated);
        return updated;
    }

    /**
     * Handles group moderation commands. Returns true if the message matched one of these commands.
     */
    public boolean handleGroupCommand(AbsSender sender, Update update) throws TelegramApiException {
        Message message = update.getMessage();
        if (message == null || !message.hasText() || message.getFrom() == null) return false;
        String text = message.getText().trim();
        if (!text.startsWith("/")) return false;

        String[] parts = text.split("\\s+", 2);
        String cmd = stripBotMention(parts[0]);
        if (cmd == null) return false;
        String arg = parts.length > 1 ? parts[1].trim() : "";

        switch (cmd) {
            case "/warn":
                handleWarn(sender, update, arg);
                return true;
            case "/unwarn":
                handleUnwarn(sender, update);
                return true;
            case "/warns":
                handleWarns(sender, update);
                return true;
            case "/purge":
                handlePurge(sender, update);
                return true;
            case "/trust":
                handleTrust(sender, update, arg, true);
                return true;
            case "/untrust":
                handleTrust(sender, update, arg, false);
                return true;
            case "/trustlist":
                handleTrustList(sender, update);
                return true;
            default:
                return false;
        }
    }

    private String stripBotMention(String token) {
        String lower = token.toLowerCase(java.util.Locale.ROOT);
        int at = lower.indexOf('@');
        if (at == -1) return lower;
        String botName = botName();
        if (botName != null && lower.substring(at + 1).equalsIgnoreCase(botName)) {
            return lower.substring(0, at);
        }
        return null;
    }

    String botName() {
        return BaseInfo.getBotName();
    }

    private void handleWarn(AbsSender sender, Update update, String reason) throws TelegramApiException {
        Message msg = update.getMessage();
        String groupId = msg.getChatId().toString();
        if (!checkUser.isGroupAdmin(sender, update)) {
            replyTimed(sender, msg, "仅群管理员可使用 /warn。", 10);
            return;
        }
        Message reply = msg.getReplyToMessage();
        if (reply == null || reply.getFrom() == null) {
            replyTimed(sender, msg, "请回复需要警告的成员消息，再发送 /warn [原因]。", 15);
            return;
        }
        User target = reply.getFrom();
        if (isTargetAdmin(sender, groupId, target.getId())) {
            replyTimed(sender, msg, "无法警告群主或管理员。", 10);
            return;
        }

        WarnSettings settings = getWarnSettings(groupId);
        long now = System.currentTimeMillis() / 1000L;
        long expiresAt = now + settings.expireDays * 86400L;
        String safeReason = StringUtils.hasText(reason) ? reason.substring(0, Math.min(reason.length(), 180)) : "违反群规";
        long actorId = msg.getFrom().getId();

        db.update("DELETE FROM group_user_warnings WHERE group_id=? AND user_id=? AND expires_at<=?",
                Long.parseLong(groupId), target.getId(), now);
        db.update("INSERT INTO group_user_warnings(group_id, user_id, actor_id, reason, created_at, expires_at) VALUES(?,?,?,?,?,?)",
                Long.parseLong(groupId), target.getId(), actorId, safeReason, now, expiresAt);

        Integer activeCount = db.queryForObject(
                "SELECT COUNT(*) FROM group_user_warnings WHERE group_id=? AND user_id=? AND expires_at>?",
                Integer.class, Long.parseLong(groupId), target.getId(), now);
        int count = activeCount == null ? 1 : activeCount;
        String targetName = ManagementMenu.escape(target.getFirstName());

        if (count >= settings.warnLimit) {
            String punishment = applyWarnPunishment(sender, groupId, target.getId(), settings.warnAction);
            db.update("DELETE FROM group_user_warnings WHERE group_id=? AND user_id=?",
                    Long.parseLong(groupId), target.getId());
            audit.record(groupId, Long.toString(target.getId()), "ADMIN_WARN_LIMIT",
                    "警告达上限(" + count + "/" + settings.warnLimit + ")，执行：" + punishment + "，原因：" + safeReason,
                    null, reply.getMessageId());
            replyTimedHtml(sender, msg,
                    "⚠️ <a href=\"tg://user?id=" + target.getId() + "\">" + targetName + "</a> 警告已达上限（<b>"
                            + count + "/" + settings.warnLimit + "</b>）\n原因：" + ManagementMenu.escape(safeReason)
                            + "\n已自动执行：<b>" + punishment + "</b>，警告计数已重置。", 30);
        } else {
            audit.record(groupId, Long.toString(target.getId()), "ADMIN_WARN",
                    "第 " + count + "/" + settings.warnLimit + " 次警告，原因：" + safeReason,
                    null, reply.getMessageId());
            replyTimedHtml(sender, msg,
                    "⚠️ 已警告 <a href=\"tg://user?id=" + target.getId() + "\">" + targetName + "</a>（<b>"
                            + count + "/" + settings.warnLimit + "</b>）\n原因：" + ManagementMenu.escape(safeReason)
                            + "\n满 " + settings.warnLimit + " 次将自动" + actionLabel(settings.warnAction) + "。", 30);
        }
    }

    private String applyWarnPunishment(AbsSender sender, String groupId, long userId, String action) {
        try {
            if ("ban".equals(action)) {
                sender.execute(BanChatMember.builder().chatId(groupId).userId(userId).build());
                return "永久封禁";
            } else if ("kick".equals(action)) {
                sender.execute(BanChatMember.builder().chatId(groupId).userId(userId).build());
                sender.execute(UnbanChatMember.builder().chatId(groupId).userId(userId).onlyIfBanned(true).build());
                return "移出群组";
            } else {
                restrictUser.restrictUser(sender, userId, groupId, DEFAULT_MUTE_SECONDS);
                return "禁言 1 小时";
            }
        } catch (TelegramApiException e) {
            log.warn("Warn limit punishment failed: groupId={}, userId={}, action={}", groupId, userId, action, e);
            return actionLabel(action) + "（执行失败，请检查机器人权限）";
        }
    }

    public String recordAutomatedWarning(AbsSender sender, String groupId, long userId, String reason, Integer messageId) {
        WarnSettings settings = getWarnSettings(groupId);
        long now = System.currentTimeMillis() / 1000L;
        long expiresAt = now + settings.expireDays * 86400L;
        String safeReason = StringUtils.hasText(reason) ? reason.substring(0, Math.min(reason.length(), 180)) : "自动拦截广告";
        db.update("DELETE FROM group_user_warnings WHERE group_id=? AND user_id=? AND expires_at<=?",
                Long.parseLong(groupId), userId, now);
        db.update("INSERT INTO group_user_warnings(group_id, user_id, actor_id, reason, created_at, expires_at) VALUES(?,?,?,?,?,?)",
                Long.parseLong(groupId), userId, 0L, safeReason, now, expiresAt);
        Integer activeCount = db.queryForObject(
                "SELECT COUNT(*) FROM group_user_warnings WHERE group_id=? AND user_id=? AND expires_at>?",
                Integer.class, Long.parseLong(groupId), userId, now);
        int count = activeCount == null ? 1 : activeCount;
        if (count >= settings.warnLimit) {
            String punishment = applyWarnPunishment(sender, groupId, userId, settings.warnAction);
            db.update("DELETE FROM group_user_warnings WHERE group_id=? AND user_id=?",
                    Long.parseLong(groupId), userId);
            return "警告达上限(" + count + "/" + settings.warnLimit + ")，已自动执行：" + punishment;
        }
        return "记警告(" + count + "/" + settings.warnLimit + ")";
    }

    public static String actionLabel(String action) {
        if ("ban".equals(action)) return "永久封禁";
        if ("kick".equals(action)) return "移出群组";
        return "禁言 1 小时";
    }

    private void handleUnwarn(AbsSender sender, Update update) throws TelegramApiException {
        Message msg = update.getMessage();
        String groupId = msg.getChatId().toString();
        if (!checkUser.isGroupAdmin(sender, update)) {
            replyTimed(sender, msg, "仅群管理员可使用 /unwarn。", 10);
            return;
        }
        Message reply = msg.getReplyToMessage();
        if (reply == null || reply.getFrom() == null) {
            replyTimed(sender, msg, "请回复需要撤销警告的成员消息，再发送 /unwarn。", 15);
            return;
        }
        long targetId = reply.getFrom().getId();
        long now = System.currentTimeMillis() / 1000L;
        List<Long> ids = db.queryForList(
                "SELECT id FROM group_user_warnings WHERE group_id=? AND user_id=? AND expires_at>? ORDER BY id DESC LIMIT 1",
                Long.class, Long.parseLong(groupId), targetId, now);
        if (ids.isEmpty()) {
            replyTimed(sender, msg, "该成员当前没有有效警告记录。", 15);
            return;
        }
        db.update("DELETE FROM group_user_warnings WHERE id=?", ids.get(0));
        Integer remaining = db.queryForObject(
                "SELECT COUNT(*) FROM group_user_warnings WHERE group_id=? AND user_id=? AND expires_at>?",
                Integer.class, Long.parseLong(groupId), targetId, now);
        int left = remaining == null ? 0 : remaining;
        audit.record(groupId, Long.toString(targetId), "ADMIN_UNWARN", "撤销 1 次警告，剩余 " + left + " 次", null, null);
        replyTimed(sender, msg, "✅ 已撤销 1 次警告，当前剩余有效警告：" + left + " 次。", 15);
    }

    private void handleWarns(AbsSender sender, Update update) throws TelegramApiException {
        Message msg = update.getMessage();
        String groupId = msg.getChatId().toString();
        User target = (msg.getReplyToMessage() != null && msg.getReplyToMessage().getFrom() != null)
                ? msg.getReplyToMessage().getFrom()
                : msg.getFrom();
        WarnSettings settings = getWarnSettings(groupId);
        long now = System.currentTimeMillis() / 1000L;
        List<String> reasons = db.queryForList(
                "SELECT reason FROM group_user_warnings WHERE group_id=? AND user_id=? AND expires_at>? ORDER BY id ASC",
                String.class, Long.parseLong(groupId), target.getId(), now);
        String name = ManagementMenu.escape(target.getFirstName());
        if (reasons.isEmpty()) {
            replyTimedHtml(sender, msg, "📋 <a href=\"tg://user?id=" + target.getId() + "\">" + name + "</a> 当前没有有效警告（0/" + settings.warnLimit + "）。", 20);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("📋 <a href=\"tg://user?id=").append(target.getId()).append("\">").append(name)
                .append("</a> 当前有效警告：<b>").append(reasons.size()).append("/").append(settings.warnLimit).append("</b>\n");
        for (int i = 0; i < reasons.size(); i++) {
            sb.append(i + 1).append(". ").append(ManagementMenu.escape(reasons.get(i))).append("\n");
        }
        replyTimedHtml(sender, msg, sb.toString(), 25);
    }

    private void handlePurge(AbsSender sender, Update update) throws TelegramApiException {
        Message msg = update.getMessage();
        String groupId = msg.getChatId().toString();
        if (!checkUser.isGroupAdmin(sender, update)) {
            replyTimed(sender, msg, "仅群管理员可使用 /purge。", 10);
            return;
        }
        Message reply = msg.getReplyToMessage();
        if (reply == null) {
            replyTimed(sender, msg, "请回复清理起点的消息，再发送 /purge（单次最多清理 100 条）。", 15);
            return;
        }
        int startId = reply.getMessageId();
        int endId = msg.getMessageId();
        if (endId < startId) {
            return;
        }
        int effectiveStart = Math.max(startId, endId - MAX_PURGE_SPAN + 1);
        int deleted = 0;
        for (int id = endId; id >= effectiveStart; id--) {
            try {
                if (Boolean.TRUE.equals(sender.execute(new DeleteMessage(groupId, id)))) {
                    deleted++;
                }
            } catch (TelegramApiException ignored) {
                // Skip already-deleted or non-existent message IDs in the range.
            }
        }
        audit.record(groupId, Long.toString(msg.getFrom().getId()), "ADMIN_PURGE",
                "批量清屏：" + effectiveStart + "~" + endId + "（实际删除 " + deleted + " 条）", null, null);
        SendMessage notice = SendMessage.builder()
                .chatId(groupId)
                .text("🧹 批量清屏完成，已清理 " + deleted + " 条消息。")
                .build();
        if (Boolean.TRUE.equals(msg.getIsTopicMessage())) {
            notice.setMessageThreadId(msg.getMessageThreadId());
        }
        timerDelete.sendTimedMessage(sender, notice, 5);
    }

    private void handleTrust(AbsSender sender, Update update, String arg, boolean add) throws TelegramApiException {
        Message msg = update.getMessage();
        String groupId = msg.getChatId().toString();
        if (!checkUser.isGroupAdmin(sender, update)) {
            replyTimed(sender, msg, "仅群管理员可管理信任白名单。", 10);
            return;
        }
        Long targetId = null;
        if (msg.getReplyToMessage() != null && msg.getReplyToMessage().getFrom() != null) {
            targetId = msg.getReplyToMessage().getFrom().getId();
        } else if (arg.matches("[1-9][0-9]{0,18}")) {
            targetId = Long.parseLong(arg);
        }
        if (targetId == null) {
            replyTimed(sender, msg, "请回复成员消息，或在指令后附用户 ID（例如 " + (add ? "/trust 123456" : "/untrust 123456") + "）。", 15);
            return;
        }
        long actor = msg.getFrom().getId();
        if (add) {
            boolean added = guardPolicy.trustUser(groupId, targetId, actor);
            replyTimed(sender, msg, added
                    ? "✅ 已将用户 " + targetId + " 加入本群信任白名单（免受内容锁、新人限制、关键词与防刷屏误伤）。"
                    : "用户 " + targetId + " 已在信任白名单中。", 15);
        } else {
            boolean removed = guardPolicy.untrustUser(groupId, targetId, actor);
            replyTimed(sender, msg, removed
                    ? "✅ 已将用户 " + targetId + " 移出本群信任白名单。"
                    : "用户 " + targetId + " 不在信任白名单中。", 15);
        }
    }

    private void handleTrustList(AbsSender sender, Update update) throws TelegramApiException {
        Message msg = update.getMessage();
        String groupId = msg.getChatId().toString();
        if (!checkUser.isGroupAdmin(sender, update)) {
            replyTimed(sender, msg, "仅群管理员可查看信任白名单。", 10);
            return;
        }
        List<Long> ids = guardPolicy.listTrustedUsers(groupId);
        if (ids.isEmpty()) {
            replyTimed(sender, msg, "本群信任白名单暂无成员。", 15);
            return;
        }
        String joined = ids.stream().map(Object::toString).collect(Collectors.joining("、"));
        replyTimed(sender, msg, "🛡️ 本群信任白名单（" + ids.size() + " 人）：\n" + joined, 25);
    }

    private boolean isTargetAdmin(AbsSender sender, String groupId, long userId) {
        try {
            ChatMember member = sender.execute(GetChatMember.builder().chatId(groupId).userId(userId).build());
            return member instanceof ChatMemberOwner || member instanceof ChatMemberAdministrator;
        } catch (TelegramApiException e) {
            return false;
        }
    }

    private void replyTimed(AbsSender sender, Message origin, String text, int seconds) {
        SendMessage notice = SendMessage.builder()
                .chatId(origin.getChatId().toString())
                .text(text)
                .replyToMessageId(origin.getMessageId())
                .allowSendingWithoutReply(true)
                .build();
        if (Boolean.TRUE.equals(origin.getIsTopicMessage())) {
            notice.setMessageThreadId(origin.getMessageThreadId());
        }
        timerDelete.sendTimedMessage(sender, notice, seconds);
    }

    private void replyTimedHtml(AbsSender sender, Message origin, String html, int seconds) {
        SendMessage notice = SendMessage.builder()
                .chatId(origin.getChatId().toString())
                .parseMode("HTML")
                .text(html)
                .replyToMessageId(origin.getMessageId())
                .allowSendingWithoutReply(true)
                .build();
        if (Boolean.TRUE.equals(origin.getIsTopicMessage())) {
            notice.setMessageThreadId(origin.getMessageThreadId());
        }
        timerDelete.sendTimedMessage(sender, notice, seconds);
    }

    public static class WarnSettings {
        public final int warnLimit;
        public final String warnAction;
        public final int expireDays;

        public WarnSettings(int warnLimit, String warnAction, int expireDays) {
            this.warnLimit = warnLimit;
            this.warnAction = warnAction;
            this.expireDays = expireDays;
        }

        public static WarnSettings defaults() {
            return new WarnSettings(3, "mute", 30);
        }
    }
}
