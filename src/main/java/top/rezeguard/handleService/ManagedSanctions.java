package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.BanChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.UnbanChatMember;
import org.telegram.telegrambots.meta.api.objects.ChatPermissions;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberBanned;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberRestricted;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.sqlService.AuditLogService;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.IntStream;

@Slf4j
@Service
public class ManagedSanctions {
    private final JdbcTemplate db;
    private final AuditLogService audit;
    private final TaskScheduler scheduler;
    private final Object[] locks = IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();

    public ManagedSanctions(JdbcTemplate db, AuditLogService audit, TaskScheduler scheduler) {
        this.db = db;
        this.audit = audit;
        this.scheduler = scheduler;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS managed_sanction (group_id BIGINT NOT NULL, user_id BIGINT NOT NULL,"
                + " token CHAR(32) NOT NULL, mute BOOLEAN NOT NULL, until_at INT NOT NULL,"
                + " PRIMARY KEY(group_id,user_id,mute), KEY sanction_expiry(mute,until_at)) ENGINE=InnoDB");
    }

    public void start(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                for (Sanction sanction : db.query("SELECT * FROM managed_sanction WHERE mute=FALSE AND until_at>0"
                                + " AND until_at<=? ORDER BY until_at LIMIT 50", this::read, Instant.now().getEpochSecond())) {
                    try {
                        undo(sender, sanction.group, sanction.user, sanction.mute, sanction.token, null);
                    } catch (TelegramApiException e) {
                        log.warn("临时封禁恢复暂未获确认：group={}, user={}", sanction.group, sanction.user);
                    }
                }
            } catch (RuntimeException e) {
                log.warn("临时封禁恢复查询失败", e);
            }
        }, 5000);
    }

    boolean apply(AbsSender sender, String group, long user, boolean mute, Integer until,
                  String action, String reason, Integer message) throws TelegramApiException {
        synchronized (lock(group, user)) {
            if (!mute && until != null) {
                ChatMember current = sender.execute(GetChatMember.builder().chatId(group).userId(user).build());
                if (current instanceof ChatMemberBanned) {
                    Integer currentUntil = ((ChatMemberBanned) current).getUntilDate();
                    if (currentUntil == null || currentUntil == 0 || currentUntil > until) return false;
                }
            }
            String token = UUID.randomUUID().toString().replace("-", "");
            boolean confirmed = mute ? restrict(sender, group, user, until, false)
                    : Boolean.TRUE.equals(sender.execute(BanChatMember.builder().chatId(group).userId(user).untilDate(until).build()));
            if (!confirmed) return false;
            db.update("INSERT INTO managed_sanction(group_id,user_id,token,mute,until_at) VALUES(?,?,?,?,?)"
                    + " ON DUPLICATE KEY UPDATE token=VALUES(token),until_at=VALUES(until_at)",
                    Long.parseLong(group), user, token, mute, until == null ? 0 : until);
            audit.record(group, Long.toString(user), action, reason, "sanction:" + token + (mute ? ":m" : ":b"), message);
            return true;
        }
    }

    String undo(AbsSender sender, String group, long user, boolean mute, String token, Long actor)
            throws TelegramApiException {
        synchronized (lock(group, user)) {
            var rows = db.query("SELECT * FROM managed_sanction WHERE group_id=? AND user_id=? AND mute=? AND token=?",
                    this::read, Long.parseLong(group), user, mute, token);
            if (rows.isEmpty()) return "该处罚已撤销或被更新。";
            Sanction sanction = rows.get(0);
            ChatMember member = sender.execute(GetChatMember.builder().chatId(group).userId(user).build());
            if (member == null) return "暂时无法核实成员状态，可重试。";
            Integer until = mute && member instanceof ChatMemberRestricted ? ((ChatMemberRestricted) member).getUntilDate()
                    : !mute && member instanceof ChatMemberBanned ? ((ChatMemberBanned) member).getUntilDate() : null;
            if (until == null || until != sanction.until) {
                forget(sanction);
                boolean ended = !mute && sanction.until > 0 && sanction.until <= Instant.now().getEpochSecond()
                        && ("left".equals(member.getStatus()) || "member".equals(member.getStatus()));
                if (ended) audit.record(group, Long.toString(user), "TEMPBAN_EXPIRED", "临时封禁已到期", null, null);
                return ended ? "临时封禁已到期。" : "当前成员状态已改变。";
            }
            boolean confirmed = mute ? restrict(sender, group, user, null, true)
                    : Boolean.TRUE.equals(sender.execute(UnbanChatMember.builder().chatId(group).userId(user)
                            .onlyIfBanned(true).build()));
            if (!confirmed) return "Telegram 未确认恢复，可重试。";
            forget(sanction);
            audit.record(group, Long.toString(user), actor == null ? "TEMPBAN_EXPIRED" : "SANCTION_UNDONE",
                    actor == null ? "临时封禁到期恢复" : "操作者 " + actor + " 撤销处罚", null, null);
            return "已撤销处罚。";
        }
    }

    void clear(String group, long user, boolean mute) {
        synchronized (lock(group, user)) {
            db.update("DELETE FROM managed_sanction WHERE group_id=? AND user_id=? AND mute=?", Long.parseLong(group), user, mute);
        }
    }

    private void forget(Sanction sanction) {
        db.update("DELETE FROM managed_sanction WHERE group_id=? AND user_id=? AND mute=? AND token=?",
                Long.parseLong(sanction.group), sanction.user, sanction.mute, sanction.token);
    }

    private Object lock(String group, long user) {
        return locks[Math.floorMod(31 * group.hashCode() + Long.hashCode(user), locks.length)];
    }

    static boolean restrict(AbsSender sender, String group, long user, Integer until, boolean enabled)
            throws TelegramApiException {
        ChatPermissions permissions = ChatPermissions.builder().canSendMessages(enabled).canSendAudios(enabled)
                .canSendDocuments(enabled).canSendPhotos(enabled).canSendVideos(enabled).canSendVideoNotes(enabled)
                .canSendVoiceNotes(enabled).canSendPolls(enabled).canSendOtherMessages(enabled).canAddWebPagePreviews(enabled)
                .canChangeInfo(enabled).canInviteUsers(enabled).canPinMessages(enabled).canManageTopics(enabled).build();
        return Boolean.TRUE.equals(sender.execute(RestrictChatMember.builder().chatId(group).userId(user)
                .permissions(permissions).useIndependentChatPermissions(true).untilDate(until).build()));
    }

    private Sanction read(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Sanction(rs.getString("group_id"), rs.getLong("user_id"), rs.getString("token"),
                rs.getBoolean("mute"), rs.getInt("until_at"));
    }

    private record Sanction(String group, long user, String token, boolean mute, int until) {}
}
