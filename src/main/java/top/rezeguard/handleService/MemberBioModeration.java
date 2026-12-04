package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.utils.CheckUser;

import java.time.Duration;

@Slf4j
@Service
public class MemberBioModeration {
    private final GroupResources settings;
    private final StringRedisTemplate redis;
    private final GroupGuardPolicyService guard;
    private final CheckUser users;
    private final SuperAntiAdService antiAd;
    private final ManagedSanctions sanctions;
    private final ModerationDryRun dryRun;
    private final AuditLogService audit;

    public MemberBioModeration(GroupResources settings, StringRedisTemplate redis, GroupGuardPolicyService guard,
                               CheckUser users, SuperAntiAdService antiAd, ManagedSanctions sanctions,
                               ModerationDryRun dryRun, AuditLogService audit) {
        this.settings = settings;
        this.redis = redis;
        this.guard = guard;
        this.users = users;
        this.antiAd = antiAd;
        this.sanctions = sanctions;
        this.dryRun = dryRun;
        this.audit = audit;
    }

    public boolean check(AbsSender sender, Message message) {
        if (message.getSenderChat() != null || message.getFrom() == null || Boolean.TRUE.equals(message.getFrom().getIsBot())
                || !settings.bioEnabled(message.getChatId())) return false;
        String group = message.getChatId().toString();
        long user = message.getFrom().getId();
        String cache = "reze:bio:" + group + ":" + user;
        try {
            if (Boolean.TRUE.equals(redis.hasKey(cache)) || guard.isTrusted(group, user)) return false;
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent("reze:bio:sample", "1", Duration.ofSeconds(2)))) return false;
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(cache, "checking", Duration.ofSeconds(30)))) return false;
            if (users.isLiveGroupAdministrator(sender, group, user)) {
                redis.opsForValue().set(cache, "exempt", Duration.ofMinutes(5));
                return false;
            }
            var profile = sender.execute(GetChat.builder().chatId(Long.toString(user)).build());
            if (profile == null || profile.getBio() == null) {
                redis.opsForValue().set(cache, "missing", Duration.ofMinutes(2));
                return false;
            }
            String signature = antiAd.bioAdSignature(profile.getBio());
            redis.opsForValue().set(cache, signature == null ? "clear" : "matched", Duration.ofMinutes(5));
            return signature != null && enforce(sender, message, group, user, signature);
        } catch (DataAccessException | TelegramApiException e) {
            log.debug("Bio 抽检暂不可用：group={}, user={}", group, user, e);
            return false;
        }
    }

    private boolean enforce(AbsSender sender, Message message, String group, long user, String evidence)
            throws TelegramApiException {
        String reason = "Bio 命中" + evidence;
        if (dryRun.preview(message, reason, "删除消息并封禁")) return true;
        boolean deleted = false;
        try {
            deleted = Boolean.TRUE.equals(sender.execute(new DeleteMessage(group, message.getMessageId())));
            if (deleted) audit.record(group, Long.toString(user), "BIO_AD_DELETE", reason, null, message.getMessageId());
        } catch (TelegramApiException e) {
            log.debug("Bio 广告消息未能删除：group={}, message={}", group, message.getMessageId(), e);
        }
        try {
            return sanctions.apply(sender, group, user, false, null, "BIO_AD_BAN", reason, message.getMessageId()) || deleted;
        } catch (TelegramApiException e) {
            log.debug("Bio 广告封禁未确认：group={}, user={}", group, user, e);
            return deleted;
        }
    }
}
