package top.rezeguard.handleService;

import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.telegram.telegrambots.meta.api.methods.groupadministration.BanChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.UnbanChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.ChatPermissions;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.AuditLog;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GlobalBanService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.TimerDelete;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
public class QuickModerationCommands {
    private static final Set<String> TARGET_COMMANDS = Set.of("ban", "dban", "tempban", "mute", "dmute", "unban", "unmute", "kick", "info");
    private static final Set<String> LEGACY_MENTIONS = Set.of("ban", "mute", "unban", "unmute");
    private static final Set<String> GROUP_COMMANDS = Set.of("lockall", "unlockall", "slowmode", "bansticker", "unbansticker");
    private static final DateTimeFormatter JOIN_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss VV")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private final CheckUser users;
    private final GroupControlStore controls;
    private final GroupChatLock chatLock;
    private final GroupGuardPolicyService guard;
    private final AdminModerationCommands warnings;
    private final BotRecordService records;
    private final GlobalBanService globalBans;
    private final AuditLogService audit;
    private final TimerDelete timer;
    @Autowired private ManagedSanctions sanctions;
    @Autowired private AdminActionAlerts adminAlerts;

    public QuickModerationCommands(CheckUser users, GroupControlStore controls, GroupChatLock chatLock,
                                   GroupGuardPolicyService guard, AdminModerationCommands warnings, BotRecordService records,
                                   GlobalBanService globalBans, AuditLogService audit, TimerDelete timer) {
        this.users = users;
        this.controls = controls;
        this.chatLock = chatLock;
        this.guard = guard;
        this.warnings = warnings;
        this.records = records;
        this.globalBans = globalBans;
        this.audit = audit;
        this.timer = timer;
    }

    public boolean handle(AbsSender sender, Message message) {
        if (!message.hasText() || message.getFrom() == null) return false;
        String[] parts = message.getText().strip().split("\\s+", 2);
        if (!parts[0].startsWith("/") && !parts[0].startsWith("!")) return false;
        String command = parts[0].substring(1).split("@", -1)[0].toLowerCase(Locale.ROOT);
        if (!TARGET_COMMANDS.contains(command) && !GROUP_COMMANDS.contains(command)
                || !CheckUser.matchesModerationCommand(message.getText().strip(), command)) return false;
        String args = parts.length == 2 ? parts[1] : "";
        Message reply = message.getReplyToMessage();
        if (reply == null && args.startsWith("@") && LEGACY_MENTIONS.contains(command)) return false;

        String group = message.getChatId().toString();
        boolean sticker = command.equals("bansticker") || command.equals("unbansticker");
        boolean delete = sticker || command.equals("dban") || command.equals("dmute") || command.equals("slowmode");
        boolean restrict = !sticker && !command.equals("slowmode");
        CheckUser.Permission[] required = delete && restrict
                ? new CheckUser.Permission[] {CheckUser.Permission.RESTRICT_MEMBERS, CheckUser.Permission.DELETE_MESSAGES}
                : new CheckUser.Permission[] {delete ? CheckUser.Permission.DELETE_MESSAGES : CheckUser.Permission.RESTRICT_MEMBERS};
        if (!users.hasLivePermission(sender, message, required)) {
            notice(sender, message, "请以拥有相应权限的管理员身份执行。");
            return true;
        }

        try {
            String result = GROUP_COMMANDS.contains(command)
                    ? changeGroup(sender, message, group, command, args)
                    : changeMember(sender, message, group, command, args);
            if (result != null) notice(sender, message, result);
        } catch (IllegalArgumentException e) {
            notice(sender, message, e.getMessage());
        } catch (TelegramApiException e) {
            notice(sender, message, "Telegram 未确认操作，请核对权限或稍后重试。");
        }
        return true;
    }

    private String changeGroup(AbsSender sender, Message message, String group, String command, String args)
            throws TelegramApiException {
        if ("slowmode".equals(command)) {
            if (!args.matches("[0-9]{1,4}") || Integer.parseInt(args) > 3600) {
                return "用法：/slowmode 0–3600 秒，0 为关闭。";
            }
            int seconds = Integer.parseInt(args);
            controls.setSlow(group, seconds);
            record(message, null, "SLOW_MODE_SETTINGS", "Reze 慢速模式 " + seconds + " 秒", null);
            return seconds == 0 ? "Reze 慢速模式已关闭。" : "Reze 慢速模式已开启，每位成员间隔 " + seconds + " 秒。";
        }
        if ("lockall".equals(command) || "unlockall".equals(command)) {
            GroupChatLock.Result result = chatLock.change(sender, group, "lockall".equals(command));
            if (result.changed) record(message, null, "CHAT_LOCK_SETTINGS", result.message, null);
            return result.message;
        }

        Message reply = message.getReplyToMessage();
        String name = reply == null || reply.getSticker() == null ? null
                : GroupContentModeration.stickerName(reply.getSticker().getSetName());
        if (name == null) return "请回复来自贴纸包的贴纸，再执行 /" + command + "。";
        boolean block = "bansticker".equals(command);
        if (!controls.setSticker(group, name, block)) {
            return block ? "该贴纸包已在本群拦截名单。" : "该贴纸包当前未被拦截。";
        }
        record(message, null, "STICKER_SET_SETTINGS", (block ? "拦截 " : "放行 ") + name, reply.getMessageId());
        return (block ? "已拦截贴纸包 " : "已放行贴纸包 ") + name;
    }

    private String changeMember(AbsSender sender, Message message, String group, String command, String args)
            throws TelegramApiException {
        Message reply = message.getReplyToMessage();
        String remaining = args;
        long user;
        if (reply != null) {
            if (reply.getFrom() == null || reply.getSenderChat() != null) return "请回复以个人身份发送的成员消息。";
            user = reply.getFrom().getId();
        } else {
            String[] tokens = args.split("\\s+", 2);
            if (!tokens[0].matches("[1-9][0-9]{0,18}")) return "请回复目标消息，或指定数字 Telegram ID。";
            try {
                user = Long.parseLong(tokens[0]);
            } catch (NumberFormatException e) {
                return "无效的 Telegram ID。";
            }
            remaining = tokens.length == 2 ? tokens[1] : "";
        }

        if ("info".equals(command)) return profile(sender, message, group, user);
        boolean delete = "dmute".equals(command) || "dban".equals(command);
        if (user == message.getFrom().getId() || Long.valueOf(user).equals(BaseInfo.getBotId())) {
            return "请指定其他群成员。";
        }
        ChatMember member = sender.execute(GetChatMember.builder().chatId(group).userId(user).build());
        if (member == null || member instanceof ChatMemberOwner || member instanceof ChatMemberAdministrator) {
            return "该目标无法由 Reze 处置。";
        }
        Integer evidence = reply == null ? null : reply.getMessageId();
        if (delete && evidence == null) {
            String[] target = remaining.split("\\s+", 3);
            if (target.length < 2 || !target[1].matches("[1-9][0-9]{0,9}")
                    || Long.parseLong(target[1]) > Integer.MAX_VALUE) {
                return "请回复原消息，或使用 /" + command + " 用户ID 时长 消息ID [原因]，永久用 perm。";
            }
            if (!"perm".equalsIgnoreCase(target[0])) durationSeconds(target[0]);
            evidence = Integer.valueOf(target[1]);
            remaining = target[0] + (target.length == 3 ? " " + target[2] : "");
        }
        if ("unban".equals(command)) {
            if (!Boolean.TRUE.equals(sender.execute(UnbanChatMember.builder().chatId(group).userId(user)
                    .onlyIfBanned(true).build()))) return "Telegram 未确认解封。";
            if (sanctions != null) sanctions.clear(group, user, false);
            record(message, user, "ADMIN_UNBAN", "解除封禁", evidence);
            return "已解除封禁，成员可以重新加入。";
        }
        if ("unmute".equals(command)) {
            if (!"restricted".equals(member.getStatus())) return "该成员当前没有单独的发言限制。";
            if (!restrict(sender, group, user, null, true)) return "Telegram 未确认解禁。";
            if (sanctions != null) sanctions.clear(group, user, true);
            record(message, user, "ADMIN_UNMUTE", "解除发言限制", evidence);
            return "已解除单独的发言限制。";
        }
        if ("kick".equals(command)) {
            if (!"member".equals(member.getStatus()) && !"restricted".equals(member.getStatus())) {
                return "只有当前群成员可以被踢出。";
            }
            if (!Boolean.TRUE.equals(sender.execute(BanChatMember.builder().chatId(group).userId(user)
                    .untilDate(Math.toIntExact(Instant.now().getEpochSecond() + 120)).build()))) return "Telegram 未确认踢出。";
            boolean released;
            try {
                released = Boolean.TRUE.equals(sender.execute(UnbanChatMember.builder().chatId(group).userId(user)
                        .onlyIfBanned(true).build()));
            } catch (TelegramApiException e) {
                released = false;
            }
            record(message, user, "ADMIN_KICK", released ? "已踢出" : "已踢出，临时封禁约 2 分钟到期", evidence);
            if (adminAlerts != null) adminAlerts.confirmed(message.getChatId(), message.getFrom().getId(), user);
            return released ? "已踢出，成员可以重新加入。" : "已踢出，临时封禁约 2 分钟后到期。";
        }

        String[] option = remaining.split("\\s+", 2);
        boolean hasDuration = option[0].matches("[0-9].*") || option[0].matches("[+-][0-9].*");
        boolean explicitPermanent = "perm".equalsIgnoreCase(option[0]);
        int duration = hasDuration ? durationSeconds(option[0]) : 0;
        if ("tempban".equals(command) && !hasDuration) return "请指定临时封禁时长，例如 /tempban 10m。";
        String reason = hasDuration || explicitPermanent ? (option.length == 2 ? option[1] : "") : remaining;
        Integer until = duration == 0 ? null : Math.toIntExact(Instant.now().getEpochSecond() + duration);
        boolean mute = command.endsWith("mute");
        if (mute && !message.getChat().isSuperGroupChat()) return "成员禁言适用于超级群组。";
        String action = mute ? "禁言" : "封禁";
        String length = duration == 0 ? "永久" : duration + " 秒";
        String detail = length + action + (reason.isBlank() ? "" : " · " + reason);
        String auditAction = mute ? "ADMIN_MUTE" : "tempban".equals(command) ? "ADMIN_TEMPBAN" : "ADMIN_BAN";
        boolean applied = sanctions != null ? sanctions.apply(sender, group, user, mute, until, auditAction,
                "操作者 " + message.getFrom().getId() + " · " + detail, evidence)
                : mute ? restrict(sender, group, user, until, false)
                : Boolean.TRUE.equals(sender.execute(BanChatMember.builder().chatId(group).userId(user).untilDate(until).build()));
        if (!applied) return "Telegram 未确认处置。";
        if (!mute && adminAlerts != null) adminAlerts.confirmed(message.getChatId(), message.getFrom().getId(), user);

        if (sanctions == null) record(message, user, auditAction, detail, evidence);
        if (!delete) return "已" + action + " · " + length;
        try {
            if (Boolean.TRUE.equals(sender.execute(new DeleteMessage(group, evidence)))) {
                return "已" + action + " · " + length + "，并删除原消息。";
            }
        } catch (TelegramApiException ignored) {
            // Record the confirmed punishment even when a subsequent deletion fails.
        }
        return "已" + action + " · " + length + "；原消息删除未获确认。";
    }

    private boolean restrict(AbsSender sender, String group, long user, Integer until, boolean enabled)
            throws TelegramApiException {
        ChatPermissions permissions = ChatPermissions.builder().canSendMessages(enabled).canSendAudios(enabled)
                .canSendDocuments(enabled).canSendPhotos(enabled).canSendVideos(enabled).canSendVideoNotes(enabled)
                .canSendVoiceNotes(enabled).canSendPolls(enabled).canSendOtherMessages(enabled).canAddWebPagePreviews(enabled)
                .canChangeInfo(enabled).canInviteUsers(enabled).canPinMessages(enabled).canManageTopics(enabled).build();
        return Boolean.TRUE.equals(sender.execute(RestrictChatMember.builder().chatId(group).userId(user)
                .permissions(permissions).useIndependentChatPermissions(true).untilDate(until).build()));
    }

    static int durationSeconds(String input) {
        String value = input.toLowerCase(Locale.ROOT);
        if (!value.matches("[0-9]{1,9}[smhd]?")) throw new IllegalArgumentException("无效时长。可用 10m、2h、1d 或秒数。");
        char unit = value.charAt(value.length() - 1);
        long amount = Long.parseLong(Character.isDigit(unit) ? value : value.substring(0, value.length() - 1));
        if (unit == 'm') amount *= 60;
        if (unit == 'h') amount *= 3600;
        if (unit == 'd') amount *= 86400;
        if (amount < 60 || amount > 365L * 86400L) {
            throw new IllegalArgumentException("临时时长须在 60 秒至 365 天内。");
        }
        return (int) amount;
    }

    private String profile(AbsSender sender, Message message, String group, long user) {
        String id = Long.toString(user);
        BotRecord record = records.selBotRecordByGidAndUid(group, id);
        StringBuilder text = new StringBuilder("成员违规画像 · 群 ").append(group).append("\nTG ID ").append(id)
                .append("\n入群时间 ").append(joinTime(record))
                .append("\n信任白名单 ").append(guard.isTrusted(group, user) ? "是" : "否")
                .append("\n有效警告 ").append(warnings.activeWarningCount(group, user))
                .append(" · 刷屏 ").append(record == null || record.getFloodcount() == null ? 0 : record.getFloodcount())
                .append("\n跨群黑名单 ").append(globalBans.getGlobalBan(id) == null ? "未查到记录" : "有记录")
                .append("\n近期审计");
        List<AuditLog> entries = audit.selRecentByGidAndUid(group, id, 5);
        if (entries.isEmpty()) text.append("\n暂无记录");
        for (AuditLog entry : entries) {
            String reason = entry.getReason();
            text.append("\n").append(entry.getCreatetime()).append(" · ").append(entry.getAction());
            if (reason != null) text.append(" · ").append(reason, 0, Math.min(100, reason.length()));
        }
        try {
            Message sent = sender.execute(SendMessage.builder().chatId(message.getFrom().getId().toString()).text(text.toString()).build());
            return sent == null ? "Telegram 未确认私信送达。" : "成员画像已发送给你。";
        } catch (TelegramApiException e) {
            return "请先私聊 Reze 发送 /start，再查询成员画像。";
        }
    }

    private String joinTime(BotRecord record) {
        if (record == null || record.getJointimestamp() == null) return "未知";
        String raw = record.getJointimestamp();
        try {
            long time = Long.parseLong(raw);
            if (raw.length() == 10) return JOIN_TIME.format(Instant.ofEpochSecond(time));
            if (raw.length() == 13) return JOIN_TIME.format(Instant.ofEpochMilli(time));
        } catch (NumberFormatException ignored) {
        }
        return "未知";
    }

    private void record(Message message, Long user, String action, String reason, Integer evidence) {
        audit.record(message.getChatId().toString(), user == null ? null : user.toString(), action,
                "操作者 " + message.getFrom().getId() + " · " + reason, null, evidence);
    }

    private void notice(AbsSender sender, Message message, String text) {
        SendMessage notice = SendMessage.builder().chatId(message.getChatId().toString())
                .replyToMessageId(message.getMessageId()).allowSendingWithoutReply(true).text(text).build();
        if (Boolean.TRUE.equals(message.getIsTopicMessage())) notice.setMessageThreadId(message.getMessageThreadId());
        timer.sendTimedMessage(sender, notice, 15);
    }
}
