package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.send.SendVideo;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberRestricted;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.GlobalBanService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.TimerDelete;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

@Slf4j
@Service
public class GroupResources {
    private static final String TAG = "[\\p{L}\\p{N}_-]{1,24}";
    private final JdbcTemplate db;
    private final TaskScheduler scheduler;
    private final AuditLogService audit;
    private final CheckUser permissions;
    private final TimerDelete timer;
    private final Object[] welcomeLocks = IntStream.range(0, 32).mapToObj(i -> new Object()).toArray();

    public GroupResources(JdbcTemplate db, TaskScheduler scheduler, AuditLogService audit, CheckUser permissions, TimerDelete timer) {
        this.db = db;
        this.scheduler = scheduler;
        this.audit = audit;
        this.permissions = permissions;
        this.timer = timer;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS group_community (group_id BIGINT PRIMARY KEY,"
                + " entry_gate BOOLEAN NOT NULL DEFAULT FALSE, bio_check BOOLEAN NOT NULL DEFAULT FALSE,"
                + " welcome_text VARCHAR(1000), welcome_ttl INT NOT NULL DEFAULT 60, rules_text VARCHAR(3000))"
                + " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        db.execute("CREATE TABLE IF NOT EXISTS group_resource_note (group_id BIGINT NOT NULL, tag VARCHAR(80) NOT NULL,"
                + " body VARCHAR(2000) NOT NULL, url VARCHAR(1000), ttl INT NOT NULL, PRIMARY KEY(group_id,tag))"
                + " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin");
        db.execute("CREATE TABLE IF NOT EXISTS group_welcome_message (group_id BIGINT NOT NULL, message_id INT NOT NULL,"
                + " expires_at BIGINT NOT NULL, next_at BIGINT NOT NULL, PRIMARY KEY(group_id,message_id),"
                + " KEY welcome_expiry(next_at)) ENGINE=InnoDB");
    }

    public void start(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                for (Welcome message : db.query("SELECT group_id,message_id FROM group_welcome_message"
                        + " WHERE next_at<=? ORDER BY next_at LIMIT 30",
                        (rs, row) -> new Welcome(rs.getLong(1), rs.getInt(2)), now())) deleteWelcome(sender, message);
            } catch (RuntimeException e) {
                log.warn("欢迎语到期清理失败", e);
            }
        }, 2000);
    }

    boolean entryEnabled(long group) {
        return Boolean.TRUE.equals(db.query("SELECT entry_gate FROM group_community WHERE group_id=?",
                rs -> rs.next() && rs.getBoolean(1), group));
    }

    boolean bioEnabled(long group) {
        return Boolean.TRUE.equals(db.query("SELECT bio_check FROM group_community WHERE group_id=?",
                rs -> rs.next() && rs.getBoolean(1), group));
    }

    public boolean groupCommand(AbsSender sender, Message message) throws TelegramApiException {
        if (!message.hasText() || message.getFrom() == null) return false;
        String[] tokens = message.getText().strip().split("\\s+", 2);
        String arguments = tokens.length == 2 ? tokens[1].strip() : "";
        if (CheckUser.matchesModerationCommand(tokens[0], "community")) {
            CheckUser.Permission needed = arguments.matches("entry(?:\\s.*)?")
                    ? CheckUser.Permission.INVITE_USERS : CheckUser.Permission.DELETE_MESSAGES;
            if (!permissions.hasLivePermission(sender, message, needed)) return respond(sender, message, "需要本群相应的管理权限。");
            return respond(sender, message, configure(message, arguments));
        }
        if (CheckUser.matchesModerationCommand(tokens[0], "rules")) {
            if (arguments.equals("set") || arguments.startsWith("set ") || "off".equals(arguments)) {
                if (!mayEdit(sender, message)) return respond(sender, message, "需要本群管理权限。");
                String text = "off".equals(arguments) ? null : arguments.substring(3).strip();
                if (text != null && (text.isEmpty() || text.length() > 3000)) return respond(sender, message, "用法：/rules set 群规文字。");
                db.update("INSERT INTO group_community(group_id,rules_text) VALUES(?,?)"
                        + " ON DUPLICATE KEY UPDATE rules_text=VALUES(rules_text)", message.getChatId(), text);
                changed(message, "更新群规");
                return respond(sender, message, "已更新群规。");
            }
            publishRules(sender, message.getChatId(), message.getChatId(), true);
            return true;
        }
        if (CheckUser.matchesModerationCommand(tokens[0], "notes")) {
            if (arguments.startsWith("set ") || arguments.startsWith("del ")) {
                if (!mayEdit(sender, message)) return respond(sender, message, "需要本群管理权限。");
                return respond(sender, message, editNote(message, arguments));
            }
            return showNote(sender, message, arguments.replaceFirst("^#", ""), true);
        }
        return tokens.length == 1 && tokens[0].matches("#" + TAG)
                && showNote(sender, message, tokens[0].substring(1), false);
    }

    public boolean privateRules(AbsSender sender, Message message, String payload) throws TelegramApiException {
        if (message.getFrom() == null || !message.getChatId().equals(message.getFrom().getId())) return false;
        String group = null;
        if (payload != null && payload.matches("p2rules_-[0-9]{1,18}")) group = payload.substring(8);
        if (message.hasText()) {
            String[] parts = message.getText().strip().split("\\s+", 2);
            if (CheckUser.matchesModerationCommand(parts[0], "rules")) {
                group = parts.length == 2 ? parts[1].strip() : "";
            }
        }
        if (group == null) return false;
        if (!group.matches("-[0-9]{1,18}")) return respond(sender, message, "请发送 /rules 群组ID，或使用群规消息的私聊按钮。");
        try {
            var member = sender.execute(GetChatMember.builder().chatId(group).userId(message.getFrom().getId()).build());
            if (member != null && ("creator".equals(member.getStatus()) || "administrator".equals(member.getStatus())
                    || "member".equals(member.getStatus())
                    || member instanceof ChatMemberRestricted restricted && Boolean.TRUE.equals(restricted.getIsMember()))) {
                publishRules(sender, Long.parseLong(group), message.getChatId(), false);
                return true;
            }
        } catch (TelegramApiException e) {
            log.debug("不能核对私聊群规成员身份：group={}", group);
        }
        return respond(sender, message, "只有当前群成员可以私聊查看群规。");
    }

    private String configure(Message message, String arguments) {
        String[] parts = arguments.split("\\s+", 3);
        long group = message.getChatId();
        if (parts.length == 2 && List.of("entry", "bio").contains(parts[0]) && List.of("on", "off").contains(parts[1])) {
            if ("entry".equals(parts[0]) && "on".equals(parts[1]) && !GlobalBanService.casConfigured()) {
                return "启用门外审批前，请在 Bot 运行环境配置 REZE_CAS_API_KEY。";
            }
            String field = "entry".equals(parts[0]) ? "entry_gate" : "bio_check";
            db.update("INSERT INTO group_community(group_id," + field + ") VALUES(?,?)"
                    + " ON DUPLICATE KEY UPDATE " + field + "=VALUES(" + field + ")", group, "on".equals(parts[1]));
            changed(message, parts[0] + " " + parts[1]);
            return "已保存群治理设置。";
        }
        if ("welcome".equals(parts[0]) && parts.length >= 2) {
            if ("off".equals(parts[1]) && parts.length == 2) {
                db.update("UPDATE group_community SET welcome_text=NULL WHERE group_id=?", group);
                changed(message, "停用自定义欢迎语");
                return "已停用自定义欢迎语。";
            }
            if (parts.length == 3 && parts[2].length() <= 1000) {
                int ttl = ttl(parts[1], false);
                if (ttl > 0) {
                    db.update("INSERT INTO group_community(group_id,welcome_text,welcome_ttl) VALUES(?,?,?)"
                            + " ON DUPLICATE KEY UPDATE welcome_text=VALUES(welcome_text),welcome_ttl=VALUES(welcome_ttl)",
                            group, parts[2], ttl);
                    changed(message, "更新自定义欢迎语");
                    return "已保存欢迎语。支持 {user} 和 {group}。";
                }
            }
        }
        return "/community entry|bio on|off\n/community welcome 秒数 文字（5–3600 秒）\n/community welcome off";
    }

    private void publishRules(AbsSender sender, long group, long destination, boolean includeButton) throws TelegramApiException {
        String text = db.query("SELECT rules_text FROM group_community WHERE group_id=?",
                rs -> rs.next() ? rs.getString(1) : null, group);
        SendMessage.SendMessageBuilder builder = SendMessage.builder().chatId(Long.toString(destination))
                .text(text == null ? "本群还没有设置群规。" : "📋 群规\n\n" + text).disableWebPagePreview(true);
        if (includeButton && text != null) {
            builder.replyMarkup(GovernanceCallbacks.buttons(List.of(InlineKeyboardButton.builder()
                    .text("私聊查看群规").url("https://t.me/" + BaseInfo.getBotName() + "?start=p2rules_" + group).build())));
        }
        sender.execute(builder.build());
    }

    private String editNote(Message message, String input) {
        String[] parts = input.split("\\s+", 5);
        String tag = parts.length < 2 ? "" : parts[1].replaceFirst("^#", "").toLowerCase(Locale.ROOT);
        if (!tag.matches(TAG)) return "标签支持字母、数字、下划线和连字符，最多 24 个字符。";
        if ("del".equals(parts[0]) && parts.length == 2) {
            db.update("DELETE FROM group_resource_note WHERE group_id=? AND tag=?", message.getChatId(), tag);
            changed(message, "删除资料 #" + tag);
            return "已删除资料 #" + tag + "。";
        }
        if (!"set".equals(parts[0]) || parts.length != 5 || parts[4].length() > 2000) {
            return "用法：/notes set 标签 秒数 链接或- 文字；/notes del 标签。";
        }
        int timeout = ttl(parts[2], true);
        String url = "-".equals(parts[3]) ? null : parts[3];
        if (timeout < 0 || url != null && !validUrl(url)) return "秒数须是 0 或 5–3600，链接须为 HTTP(S) URL。";
        db.update("INSERT INTO group_resource_note(group_id,tag,body,url,ttl) VALUES(?,?,?,?,?)"
                        + " ON DUPLICATE KEY UPDATE body=VALUES(body),url=VALUES(url),ttl=VALUES(ttl)",
                message.getChatId(), tag, parts[4], url, timeout);
        changed(message, "更新资料 #" + tag);
        return "已保存资料 #" + tag + "。";
    }

    private boolean showNote(AbsSender sender, Message message, String rawTag, boolean explicit) throws TelegramApiException {
        String tag = rawTag.toLowerCase(Locale.ROOT);
        if (tag.isEmpty()) {
            var tags = db.queryForList("SELECT tag FROM group_resource_note WHERE group_id=? ORDER BY tag LIMIT 30",
                    String.class, message.getChatId());
            return respond(sender, message, tags.isEmpty() ? "暂无资料。管理员可用 /notes set 添加。"
                    : "群资料\n" + String.join("  ", tags.stream().map(value -> "#" + value).toList()));
        }
        Note note = db.query("SELECT body,url,ttl FROM group_resource_note WHERE group_id=? AND tag=?",
                rs -> rs.next() ? new Note(rs.getString(1), rs.getString(2), rs.getInt(3)) : null, message.getChatId(), tag);
        if (note == null) return explicit && respond(sender, message, "找不到资料 #" + tag + "。");
        SendMessage card = SendMessage.builder().chatId(message.getChatId().toString())
                .text("#" + tag + "\n\n" + note.body).disableWebPagePreview(true).build();
        if (note.url != null) card.setReplyMarkup(GovernanceCallbacks.buttons(List.of(
                InlineKeyboardButton.builder().text("打开资料").url(note.url).build())));
        if (note.ttl > 0) timer.sendTimedMessage(sender, card, note.ttl);
        else sender.execute(card);
        return true;
    }

    boolean customWelcome(AbsSender sender, long group, String user, String title) {
        try {
            var config = db.query("SELECT welcome_text,welcome_ttl FROM group_community WHERE group_id=? AND welcome_text IS NOT NULL",
                    rs -> rs.next() ? new Note(rs.getString(1), null, rs.getInt(2)) : null, group);
            if (config == null) return false;
            String text = config.body.replace("{user}", user == null ? "新成员" : user)
                    .replace("{group}", title == null ? "本群" : title);
            publishWelcome(sender, group, SendMessage.builder().chatId(Long.toString(group)).text(text)
                    .disableWebPagePreview(true).build(), config.ttl);
        } catch (RuntimeException | TelegramApiException e) {
            log.warn("自定义欢迎语递送未确认：group={}", group, e);
        }
        return true;
    }

    void publishWelcome(AbsSender sender, long group, Object content, int ttl) throws TelegramApiException {
        synchronized (welcomeLocks[Math.floorMod(Long.hashCode(group), welcomeLocks.length)]) {
            Message sent;
            if (content instanceof SendMessage text) sent = sender.execute(text);
            else if (content instanceof SendPhoto photo) sent = sender.execute(photo);
            else if (content instanceof SendVideo video) sent = sender.execute(video);
            else return;
            if (sent == null) return;
            var old = db.queryForList("SELECT message_id FROM group_welcome_message WHERE group_id=?",
                    Integer.class, group);
            long expires = now() + Math.max(1, ttl);
            db.update("INSERT INTO group_welcome_message(group_id,message_id,expires_at,next_at) VALUES(?,?,?,?)",
                    group, sent.getMessageId(), expires, expires);
            for (int message : old) deleteWelcome(sender, new Welcome(group, message));
        }
    }

    private void deleteWelcome(AbsSender sender, Welcome message) {
        boolean removed = false;
        try {
            removed = Boolean.TRUE.equals(sender.execute(new DeleteMessage(Long.toString(message.group), message.message)));
        } catch (TelegramApiRequestException e) {
            removed = ReportInbox.alreadyAbsent(e.getErrorCode(), e.getApiResponse());
        } catch (TelegramApiException e) {
            log.debug("欢迎语清理未确认：group={}, message={}", message.group, message.message);
        }
        if (removed) {
            db.update("DELETE FROM group_welcome_message WHERE group_id=? AND message_id=?", message.group, message.message);
        } else {
            long time = now();
            if (db.update("DELETE FROM group_welcome_message WHERE group_id=? AND message_id=? AND expires_at<?",
                    message.group, message.message, time - 86400) == 0) {
                db.update("UPDATE group_welcome_message SET next_at=? WHERE group_id=? AND message_id=?",
                        time + 30, message.group, message.message);
            }
        }
    }

    private boolean mayEdit(AbsSender sender, Message message) {
        return permissions.hasLivePermission(sender, message, CheckUser.Permission.DELETE_MESSAGES);
    }

    private boolean respond(AbsSender sender, Message message, String text) throws TelegramApiException {
        sender.execute(SendMessage.builder().chatId(message.getChatId().toString()).text(text)
                .replyToMessageId(message.getMessageId()).allowSendingWithoutReply(true).build());
        return true;
    }

    private void changed(Message message, String detail) {
        audit.record(message.getChatId().toString(), message.getFrom().getId().toString(), "COMMUNITY_SETTINGS",
                detail, null, message.getMessageId());
    }

    private static int ttl(String raw, boolean allowZero) {
        if (!raw.matches("[0-9]{1,4}")) return -1;
        int value = Integer.parseInt(raw);
        return value == 0 && allowZero || value >= 5 && value <= 3600 ? value : -1;
    }

    private static boolean validUrl(String value) {
        try {
            URI url = URI.create(value);
            return value.length() <= 1000 && url.getHost() != null && url.getUserInfo() == null
                    && ("http".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static long now() { return Instant.now().getEpochSecond(); }
    private record Note(String body, String url, int ttl) {}
    private record Welcome(long group, int message) {}
}
