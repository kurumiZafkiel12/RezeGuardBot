package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.groupCaptch.BanOrUnBan;

import java.text.Normalizer;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

@Slf4j
@Service
public class GroupContentModeration {
    private static final Set<String> EXECUTABLE = Set.of(
            "apk", "exe", "bat", "scr", "cmd", "com", "msi", "ps1", "vbs", "vbe",
            "jse", "wsf", "lnk", "hta", "reg", "pif", "cpl");
    private final GroupControlStore store;
    private final GroupGuardPolicyService guard;
    private final CheckUser users;
    private final BanOrUnBan bans;
    private final ModerationDryRun dryRun;
    private final AuditLogService audit;
    private final StringRedisTemplate redis;

    public GroupContentModeration(GroupControlStore store, GroupGuardPolicyService guard, CheckUser users,
                                  BanOrUnBan bans, ModerationDryRun dryRun, AuditLogService audit, StringRedisTemplate redis) {
        this.store = store;
        this.guard = guard;
        this.users = users;
        this.bans = bans;
        this.dryRun = dryRun;
        this.audit = audit;
        this.redis = redis;
    }

    public boolean enforceAttachments(AbsSender sender, Update update) {
        Message message = update.getMessage();
        String group = message.getChatId().toString();
        String pack = message.getSticker() == null ? null : stickerName(message.getSticker().getSetName());
        String suffix = executableExtension(fileName(message));
        if (suffix == null && pack == null) return false;
        String mode = suffix == null ? "off" : store.get(group).fileMode;
        boolean file = suffix != null && !"off".equals(mode);
        if (!file && (pack == null || !store.hasSticker(group, pack))) return false;
        if (exempt(sender, update, true)) return false;

        boolean ban = file && "ban".equals(mode) && message.getSenderChat() == null
                && message.getFrom() != null && !Boolean.TRUE.equals(message.getFrom().getIsBot());
        String rule = file ? "高危附件后缀 ." + suffix : "拦截贴纸包 " + pack;
        if (dryRun.preview(message, rule, ban ? "删除附件并封禁发送者" : "删除消息")) return true;
        if (!delete(sender, message)) return false;
        boolean banned = ban && bans.banUserById(sender, message.getFrom().getId(), group, 0L);
        audit.record(group, subject(message), banned ? "UNSAFE_FILE_BAN" : file ? "UNSAFE_FILE_DELETE" : "STICKER_SET_DELETE",
                rule + (ban && !banned ? " · 封禁未获确认" : ""), null, message.getMessageId());
        return true;
    }

    public boolean enforceSlowMode(AbsSender sender, Update update) {
        Message message = update.getMessage();
        if (message.getFrom() == null || message.getSenderChat() != null
                || Boolean.TRUE.equals(message.getFrom().getIsBot())) return false;
        String group = message.getChatId().toString();
        GroupControlStore.Settings settings = store.get(group);
        int seconds = settings.slowSeconds;
        if (seconds <= 0 || exempt(sender, update, false)) return false;

        boolean trial = dryRun.enabled(group);
        String key = "reze:slow:" + group + ":" + message.getFrom().getId() + ":" + (trial ? "trial" : "live") + ":" + settings.slowRevision;
        String marker = message.getMediaGroupId() == null ? "m:" + message.getMessageId() : "a:" + message.getMediaGroupId();
        try {
            if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, marker, Duration.ofSeconds(seconds)))) return false;
            String previous = redis.opsForValue().get(key);
            if (previous == null || marker.equals(previous)) return false;
        } catch (DataAccessException e) {
            log.debug("群内慢速限频暂不可用，group={}", group);
            return false;
        }
        if (trial) {
            dryRun.record(group, message.getFrom().getId(), message.getMessageId(), "Reze 慢速模式", "删除间隔不足的消息");
            return true;
        }
        return delete(sender, message);
    }

    private boolean exempt(AbsSender sender, Update update, boolean live) {
        Message message = update.getMessage();
        if (message.getSenderChat() != null) return message.getChatId().equals(message.getSenderChat().getId());
        if (message.getFrom() == null) return true;
        try {
            String group = message.getChatId().toString();
            long user = message.getFrom().getId();
            if (guard.isTrusted(group, user)) return true;
            return live ? users.isLiveGroupAdministrator(sender, group, user) : users.isGroupAdmin(sender, update);
        } catch (TelegramApiException e) {
            log.debug("无法核验群内容豁免，group={}", message.getChatId());
            return true;
        }
    }

    private boolean delete(AbsSender sender, Message message) {
        try {
            return Boolean.TRUE.equals(sender.execute(new DeleteMessage(message.getChatId().toString(), message.getMessageId())));
        } catch (TelegramApiException e) {
            log.debug("群内容删除失败，group={}, message={}", message.getChatId(), message.getMessageId());
            return false;
        }
    }

    static String stickerName(String raw) {
        return raw != null && raw.matches("[A-Za-z0-9_]{1,128}") ? raw.toLowerCase(Locale.ROOT) : null;
    }

    static String executableExtension(String name) {
        if (name == null) return null;
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("\\p{Cf}", "").replaceAll("[.\\s]+$", "");
        int dot = normalized.lastIndexOf('.');
        String suffix = dot < 0 ? "" : normalized.substring(dot + 1);
        return EXECUTABLE.contains(suffix) ? suffix : null;
    }

    private static String fileName(Message message) {
        if (message.getDocument() != null) return message.getDocument().getFileName();
        if (message.getAnimation() != null) return message.getAnimation().getFileName();
        if (message.getVideo() != null) return message.getVideo().getFileName();
        if (message.getAudio() != null) return message.getAudio().getFileName();
        return null;
    }

    private static String subject(Message message) {
        if (message.getSenderChat() != null) return message.getSenderChat().getId().toString();
        return message.getFrom() == null ? null : message.getFrom().getId().toString();
    }
}
