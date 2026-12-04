package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.CreateChatInviteLink;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.RevokeChatInviteLink;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.ChatPermissions;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.ChatMemberUpdated;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.GroupInfo;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

@Slf4j
@Service
public class AntiRaidService {
    private static final int RAID_SECONDS = 1800;
    private final JdbcTemplate db;
    private final GroupInfoService groups;
    private final BotRecordService records;
    private final AuditLogService audit;
    private final TaskScheduler scheduler;
    private final Object[] locks = IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();

    public AntiRaidService(JdbcTemplate db, GroupInfoService groups, BotRecordService records,
                           AuditLogService audit, TaskScheduler scheduler) {
        this.db = db;
        this.groups = groups;
        this.records = records;
        this.audit = audit;
        this.scheduler = scheduler;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS raid_incident (group_id BIGINT PRIMARY KEY,"
                + " ends_at BIGINT NOT NULL, invite_url VARCHAR(255), cleared_at BIGINT NOT NULL DEFAULT 0) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS raid_join (group_id BIGINT NOT NULL, user_id BIGINT NOT NULL,"
                + " joined_at BIGINT NOT NULL, PRIMARY KEY(group_id,user_id), KEY raid_join_time(joined_at)) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS raid_restriction (group_id BIGINT NOT NULL, user_id BIGINT NOT NULL,"
                + " until_at INT NOT NULL, retry_at BIGINT NOT NULL DEFAULT 0, PRIMARY KEY(group_id,user_id),"
                + " KEY raid_restriction_retry(retry_at)) ENGINE=InnoDB");
    }

    public void startRecovery(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> recover(sender), 15000);
    }

    public void checkRaid(AbsSender sender, Update update) throws TelegramApiException {
        ChatMemberUpdated change = update.getChatMember();
        if (change.getChat().isSuperGroupChat()) {
            checkRaid(sender, change.getChat().getId(), change.getNewChatMember().getUser(), change.getDate());
        }
    }

    public void checkRaid(AbsSender sender, long group, User user, long eventAt) throws TelegramApiException {
        if (user == null || Boolean.TRUE.equals(user.getIsBot())) return;
        synchronized (lock(group)) {
            GroupInfo settings = groups.selAllByGroupId(Long.toString(group));
            if (settings == null || !"open".equals(settings.getAntiraidflag())) return;
            int[] policy = policy(settings.getAntiraidsetting());
            long now = now();
            if (eventAt < now - policy[0] || eventAt > now + 10) return;
            db.update("INSERT INTO raid_join(group_id,user_id,joined_at) VALUES(?,?,?)"
                    + " ON DUPLICATE KEY UPDATE joined_at=GREATEST(joined_at,?)", group, user.getId(), eventAt, eventAt);
            if (activeUntil(group) > now) return;
            Integer count = db.queryForObject("SELECT COUNT(*) FROM raid_join WHERE group_id=? AND joined_at>=?",
                    Integer.class, group, now - policy[0]);
            if (count == null || count < policy[1]) return;
            beginRaid(sender, group, now, "短时集中入群");
        }
    }

    void triggerForMatrix(AbsSender sender, long group) {
        synchronized (lock(group)) {
            GroupInfo settings = groups.selAllByGroupId(Long.toString(group));
            if (settings == null || !"open".equals(settings.getAntiraidflag())) return;
            long now = now();
            if (activeUntil(group) <= now) beginRaid(sender, group, now, "跨账号重复广告");
        }
    }

    private void beginRaid(AbsSender sender, long group, long now, String reason) {
            long end = now + RAID_SECONDS;
            db.update("INSERT INTO raid_incident(group_id,ends_at) VALUES(?,?) ON DUPLICATE KEY UPDATE"
                    + " ends_at=?,invite_url=NULL,cleared_at=0", group, end, end);
            audit.record(Long.toString(group), null, "RAID_TRIGGERED", reason + "，保护已开启", null, null);
            try {
                CreateChatInviteLink link = CreateChatInviteLink.builder().chatId(Long.toString(group))
                        .name("Reze Anti-Raid").createsJoinRequest(true).expireDate(Math.toIntExact(end)).build();
                db.update("UPDATE raid_incident SET invite_url=? WHERE group_id=? AND ends_at=?",
                        sender.execute(link).getInviteLink(), group, end);
            } catch (TelegramApiException e) {
                log.warn("Anti-Raid 无法创建审批链接：group={}", group, e);
            }
            try {
                sender.execute(SendMessage.builder().chatId(Long.toString(group))
                    .text("检测到" + reason + "，已开启临时保护。管理员可在蕾塞私聊的「Anti-Raid」查看和结束本轮。")
                    .replyMarkup(new InlineKeyboardMarkup(
                            List.of(List.of(InlineKeyboardButton.builder()
                                    .text("打开私聊群设置").url("https://t.me/" + BaseInfo.getBotName() + "?start=_groupId" + group).build()))))
                    .build());
            } catch (TelegramApiException e) {
                log.warn("Anti-Raid 提示发送失败：group={}", group, e);
            }
    }

    static int[] policy(String value) {
        if (value != null) {
            String[] fields = value.split(",", -1);
            if (fields.length == 2) {
                try {
                    int seconds = Integer.parseInt(fields[0].trim());
                    int count = Integer.parseInt(fields[1].trim());
                    if (seconds >= 10 && seconds <= 600 && count >= 2 && count <= 100) return new int[]{seconds, count};
                } catch (NumberFormatException ignored) {
                    // Use defaults for invalid legacy settings.
                }
            }
        }
        return new int[]{60, 5};
    }

    public boolean isRaidActive(String group) {
        return activeUntil(Long.parseLong(group)) > now();
    }

    public long currentEnd(long group) {
        long end = activeUntil(group);
        return end > now() ? end : 0;
    }

    private long activeUntil(long group) {
        List<Long> times = db.queryForList("SELECT ends_at FROM raid_incident WHERE group_id=? AND cleared_at=0",
                Long.class, group);
        return times.isEmpty() ? 0 : times.get(0);
    }

    public boolean handleJoinDuringRaid(AbsSender sender, long group, User user, long joinedAt) {
        if (user == null || Boolean.TRUE.equals(user.getIsBot())) return false;
        synchronized (lock(group)) {
            long end = activeUntil(group);
            if (end == 0) return false;
            GroupInfo settings = groups.selAllByGroupId(Long.toString(group));
            if (settings == null || !"open".equals(settings.getAntiraidflag())) return false;
            // Telegram otherwise interprets very short durations as permanent restrictions.
            if (end - now() < 45) return false;
            try {
                ChatMember current = member(sender, group, user.getId());
                if (HighDefenseVerification.ownsMute(Math.toIntExact(end), current)) {
                    return db.queryForObject("SELECT COUNT(*) FROM raid_restriction WHERE group_id=? AND user_id=? AND until_at=?",
                            Integer.class, group, user.getId(), end) > 0;
                }
                if (!"member".equals(current.getStatus())) return false;
                int until = Math.toIntExact(end);
                db.update("INSERT INTO raid_restriction(group_id,user_id,until_at) VALUES(?,?,?)"
                        + " ON DUPLICATE KEY UPDATE until_at=?, retry_at=0", group, user.getId(), until, until);
                // Persist intent first so a restart after Telegram accepts the request can still recover it.
                if (!apply(sender, group, user.getId(), until, false)) return false;
                records.addUserRecord(Long.toString(group), user.getId().toString(), Long.toString(joinedAt));
                audit.record(Long.toString(group), user.getId().toString(), "RAID_JOIN_RESTRICT",
                        "限制到本轮结束", null, null);
                return true;
            } catch (TelegramApiException e) {
                log.warn("Anti-Raid 限制失败：group={}, user={}", group, user.getId(), e);
                return false;
            }
        }
    }

    public boolean stop(long group, long actor, long expectedEnd) {
        synchronized (lock(group)) {
            if (db.update("UPDATE raid_incident SET cleared_at=? WHERE group_id=? AND cleared_at=0 AND ends_at=? AND ends_at>?",
                    now(), group, expectedEnd, now()) == 0) return false;
            db.update("DELETE FROM raid_join WHERE group_id=?", group);
            audit.record(Long.toString(group), Long.toString(actor), "RAID_LIFTED", "管理员结束本轮临时保护", null, null);
            return true;
        }
    }

    public String status(long group) {
        return db.query("SELECT ends_at, invite_url, cleared_at FROM raid_incident WHERE group_id=?", rs -> {
            if (!rs.next()) return "当前没有 Anti-Raid 事件。";
            long end = rs.getLong(1);
            boolean active = rs.getLong(3) == 0 && end > now();
            String link = rs.getString(2);
            return (active ? "保护中，约 " + (end - now() + 59) / 60 + " 分钟后结束。" : "本轮保护已结束。")
                    + (active && link != null ? "\n审批制链接：" + link : "");
        }, group);
    }

    public int tracked(long group) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*) FROM raid_restriction WHERE group_id=?",
                Integer.class, group));
    }

    private void recover(AbsSender sender) {
        long now = now();
        db.update("DELETE FROM raid_join WHERE joined_at < ?", now - 610);
        db.update("UPDATE raid_incident SET invite_url=NULL WHERE invite_url IS NOT NULL AND ends_at<=?", now);
        List<Long> stopped = db.queryForList("SELECT group_id FROM raid_incident"
                + " WHERE cleared_at>0 AND ends_at>? AND invite_url IS NOT NULL ORDER BY cleared_at LIMIT 25", Long.class, now);
        for (Long group : stopped) {
            synchronized (lock(group)) {
                List<String> urls = db.queryForList("SELECT invite_url FROM raid_incident"
                        + " WHERE group_id=? AND cleared_at>0 AND invite_url IS NOT NULL", String.class, group);
                if (urls.isEmpty()) continue;
                try {
                    sender.execute(RevokeChatInviteLink.builder().chatId(group.toString()).inviteLink(urls.get(0)).build());
                    db.update("UPDATE raid_incident SET invite_url=NULL WHERE group_id=? AND cleared_at>0", group);
                } catch (TelegramApiException e) {
                    // The invitation still has a Telegram-side expiration timestamp.
                    log.debug("Anti-Raid 审批链接待撤销：group={}", group);
                }
            }
        }
        db.update("DELETE FROM raid_restriction WHERE until_at <= ?", now);
        List<long[]> due = db.query("SELECT r.group_id,r.user_id,r.until_at FROM raid_restriction r"
                        + " JOIN raid_incident i ON i.group_id=r.group_id"
                        + " WHERE r.retry_at<=? AND (i.cleared_at>0 OR r.until_at<>i.ends_at)"
                        + " ORDER BY r.retry_at LIMIT 25",
                (rs, row) -> new long[]{rs.getLong(1),rs.getLong(2),rs.getLong(3)}, now);
        for (long[] row : due) {
            long group = row[0], user = row[1];
            int until = Math.toIntExact(row[2]);
            synchronized (lock(group)) {
                try {
                    if (activeUntil(group) == until) continue;
                    if (HighDefenseVerification.ownsMute(until, member(sender, group, user))) {
                        if (!apply(sender, group, user, 0, true)) {
                            defer(group, user, until);
                            continue;
                        }
                        audit.record(Long.toString(group), Long.toString(user), "RAID_RESTORED",
                                "Telegram 已确认解除本轮限制", null, null);
                    }
                    db.update("DELETE FROM raid_restriction WHERE group_id=? AND user_id=? AND until_at=?", group, user, until);
                } catch (TelegramApiException e) {
                    defer(group, user, until);
                    log.warn("Anti-Raid 恢复待重试：group={}, user={}", group, user, e);
                }
            }
        }
    }

    private void defer(long group, long user, int until) {
        db.update("UPDATE raid_restriction SET retry_at=? WHERE group_id=? AND user_id=? AND until_at=?",
                now() + 15, group, user, until);
    }

    public void handleRaidOff(AbsSender sender, Update update, AnswerCallbackQuery answer) throws TelegramApiException {
        CallbackQuery query = update.getCallbackQuery();
        answer.setText(query.getMessage() == null ? "入口已过期。" : "请在私聊群设置中结束 Anti-Raid。");
        sender.execute(answer);
    }

    private ChatMember member(AbsSender sender, long group, long user) throws TelegramApiException {
        return sender.execute(GetChatMember.builder().chatId(Long.toString(group)).userId(user).build());
    }

    private boolean apply(AbsSender sender, long group, long user, int until, boolean allow) throws TelegramApiException {
        ChatPermissions permissions = ChatPermissions.builder()
                .canSendMessages(allow).canSendAudios(allow).canSendDocuments(allow).canSendPhotos(allow)
                .canSendVideos(allow).canSendVideoNotes(allow).canSendVoiceNotes(allow).canSendPolls(allow)
                .canSendOtherMessages(allow).canAddWebPagePreviews(allow).canChangeInfo(allow)
                .canInviteUsers(allow).canPinMessages(allow).canManageTopics(allow).build();
        RestrictChatMember op = new RestrictChatMember();
        op.setChatId(Long.toString(group));
        op.setUserId(user);
        op.setPermissions(permissions);
        if (!allow) op.setUntilDate(until);
        return Boolean.TRUE.equals(sender.execute(op));
    }

    private Object lock(long group) {
        return locks[Math.floorMod(Long.hashCode(group), locks.length)];
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }
}
