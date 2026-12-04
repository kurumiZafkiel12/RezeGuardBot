package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.callBack.spamOption.AntiFlood;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GlobalBanService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.ManagementMenu;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 反刷屏:滑窗检测 + 阶梯处罚:
 * 第1次触发仅删消息警告,第2次禁言10分钟,第3次禁言1小时,第4次起永久禁言。
 * 触发次数持久化在 botrecord.floodCount。
 */
@Slf4j
@Service
public class AntiFloodService {

    private static final long MUTE_SECONDS_LEVEL_2 = 600L;
    private static final long MUTE_SECONDS_LEVEL_3 = 3600L;
    private static final long WINDOW_IDLE_NANOS = Duration.ofMinutes(1).toNanos();

    private final ConcurrentHashMap<String, FloodWindow> userGroupMessages = new ConcurrentHashMap<>();
    private final AtomicLong nextPrune = new AtomicLong(System.nanoTime() + WINDOW_IDLE_NANOS);

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private CheckUser checkUser;

    @Autowired
    private TimerDelete timerDelete;

    @Autowired
    private BotRecordService botRecordService;

    @Autowired
    private RestrictOrUnrestrictUser restrictOrUnrestrictUser;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private GlobalBanService globalBanService;

    @Autowired(required = false)
    private GroupGuardPolicyService guardPolicy;

    @Autowired private ModerationDryRun dryRun;

    private static class FloodWindow {
        final boolean simulating;
        final List<MessageInfo> messages = new ArrayList<>();
        volatile long lastSeen;

        FloodWindow(boolean simulating) {
            this.simulating = simulating;
        }
    }

    private static class MessageInfo {
        final int messageId;
        final Instant timestamp;
        final String countKey;

        MessageInfo(int messageId, Instant timestamp, String album) {
            this.messageId = messageId;
            this.timestamp = timestamp;
            this.countKey = album == null ? "message:" + messageId : "album:" + album;
        }
    }

    public void checkFlood(AbsSender sender, Update update) throws TelegramApiException {
        Message message = update.getMessage();
        if (update.hasEditedMessage() || message == null || message.getFrom() == null || message.getSenderChat() != null
                || Boolean.TRUE.equals(message.getFrom().getIsBot()) || message.getMessageId() == null
                || message.getLeftChatMember() != null || message.getPinnedMessage() != null
                || (message.getNewChatMembers() != null && !message.getNewChatMembers().isEmpty())) return;
        String groupId = message.getChatId().toString();
        Long userId = message.getFrom().getId();
        String firstName = message.getFrom().getFirstName();
        Integer messageId = message.getMessageId();
        boolean supergroup = message.getChat().isSuperGroupChat();
        Instant messageTimestamp = Instant.ofEpochMilli(System.currentTimeMillis());
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(groupId);
        if (groupInfoWithBLOBs != null && "open".equals(groupInfoWithBLOBs.getAntifloodflag())
                && StringUtils.hasText(groupInfoWithBLOBs.getAntifloodsetting()) && !checkUser.isGroupAdmin(sender, update)
                && (guardPolicy == null || !guardPolicy.isTrusted(groupId, userId))) {
            String setting = groupInfoWithBLOBs.getAntifloodsetting();
            if (!AntiFlood.validSetting(setting)) {
                log.warn("Invalid anti-flood setting for groupId={}, skipping flood check", groupId);
                return;
            }
            String[] parts = setting.split(",", -1);
            int floodSecond = Integer.parseInt(parts[0]);
            int floodInfoCount = Integer.parseInt(parts[1]);
            boolean simulating = dryRun != null && dryRun.enabled(groupId);
            String key = groupId + "_" + userId;
            List<MessageInfo> snapshot = new ArrayList<>();
            long activity = System.nanoTime();
            pruneIdleWindows(activity);
            userGroupMessages.compute(key, (k, window) -> {
                if (window == null || window.simulating != simulating) window = new FloodWindow(simulating);
                window.lastSeen = System.nanoTime();
                List<MessageInfo> messages = window.messages;
                messages.removeIf(info -> Duration.between(info.timestamp, messageTimestamp).getSeconds() > floodSecond);
                if (messages.stream().anyMatch(info -> info.messageId == messageId)) return window;
                messages.add(new MessageInfo(messageId, messageTimestamp, message.getMediaGroupId()));
                if (messages.stream().map(info -> info.countKey).distinct().count() > floodInfoCount) {
                    snapshot.addAll(messages);
                    messages.clear();  // 清空消息列表，避免连续触发
                }
                return window;
            });
            if (!snapshot.isEmpty()) {
                if (simulating || (dryRun != null && dryRun.enabled(groupId))) {
                    String action = "删除 " + snapshot.size() + " 条消息";
                    String rule = "防刷屏";
                    if (supergroup) {
                        BotRecord record = botRecordService.selBotRecordByGidAndUid(groupId, userId.toString());
                        int next = nextFloodCount(record);
                        rule += " · 按当前正式累计，第 " + next + " 次触发";
                        action += "，" + punishmentLabel(next);
                    }
                    dryRun.record(groupId, userId, messageId, rule, action);
                    return;
                }
                punishFlood(sender, groupId, userId, firstName, floodSecond, floodInfoCount, snapshot, supergroup);
            }
        }
    }

    private void pruneIdleWindows(long now) {
        long scheduled = nextPrune.get();
        if (now - scheduled < 0 || !nextPrune.compareAndSet(scheduled, now + WINDOW_IDLE_NANOS)) return;
        userGroupMessages.forEach((key, window) -> {
            if (now - window.lastSeen >= WINDOW_IDLE_NANOS) {
                userGroupMessages.computeIfPresent(key,
                        (ignored, current) -> now - current.lastSeen >= WINDOW_IDLE_NANOS ? null : current);
            }
        });
    }

    /**
     * 删除窗口内全部消息并按阶梯执行处罚。
     */
    private void punishFlood(AbsSender sender, String groupId, Long userId, String firstName,
                             int floodSecond, int floodInfoCount, List<MessageInfo> messages, boolean supergroup) throws TelegramApiException {
        int deleted = 0;
        for (MessageInfo info : messages) {
            try {
                if (Boolean.TRUE.equals(sender.execute(new DeleteMessage(groupId, info.messageId)))) deleted++;
            } catch (TelegramApiException e) {
                log.debug("删除刷屏消息失败: groupId={}, messageId={}", groupId, info.messageId);
            }
        }

        if (deleted == 0) return;
        if (!supergroup) {
            auditLogService.record(groupId, userId.toString(), "FLOOD_PUNISH",
                    "普通群防刷屏删除 " + deleted + " 条消息", null, messages.get(messages.size() - 1).messageId);
            return;
        }

        BotRecord record = botRecordService.selBotRecordByGidAndUid(groupId, userId.toString());
        if (record == null) {
            botRecordService.addUserRecord(groupId, userId.toString(), String.valueOf(System.currentTimeMillis()));
            record = botRecordService.selBotRecordByGidAndUid(groupId, userId.toString());
            if (record == null) {
                return;
            }
        }
        int current = nextFloodCount(record);
        BotRecord update = new BotRecord();
        update.setFloodcount(current);
        update.setLastmessage("flood-trigger");
        botRecordService.updateRecordByGidAndUid(groupId, userId.toString(), update);

        String punishment = punishmentLabel(current);
        if (current == 1) punishment += "(仅删除刷屏消息)";
        if (current > 3) punishment += "(如需解禁请联系管理员使用 /unmute)";
        if (current == 2) {
            restrictOrUnrestrictUser.restrictUser(sender, userId, groupId, MUTE_SECONDS_LEVEL_2);
        } else if (current == 3) {
            restrictOrUnrestrictUser.restrictUser(sender, userId, groupId, MUTE_SECONDS_LEVEL_3);
        } else if (current > 3) {
            restrictOrUnrestrictUser.restrictUser(sender, userId, groupId, 0L);
            // 跨群联动封禁写入(群开了 globalbanflag 才写入)
            try {
                GroupInfoWithBLOBs floodGroupInfo = groupInfoService.selAllByGroupId(groupId);
                if (floodGroupInfo != null && "open".equals(floodGroupInfo.getGlobalbanflag())) {
                    globalBanService.addGlobalBan(userId.toString(), "多次恶意刷屏,永久禁言", groupId);
                }
            } catch (Exception e) {
                log.warn("联动封禁写入失败: groupId={}, userId={}", groupId, userId, e);
            }
        }
        auditLogService.record(groupId, userId.toString(), "FLOOD_PUNISH",
                "第" + current + "次触发刷屏,处罚:" + punishment, null,
                messages.isEmpty() ? null : messages.get(messages.size() - 1).messageId);

        String text = String.format("用户 <b><a href=\"tg://user?id=%d\">%s</a></b> 在 <b>%d秒内</b> 连续发送<b>%d条消息</b>，触发反刷屏模式！\n累计第 <b>%d</b> 次触发，本次处罚：%s",
                userId, ManagementMenu.escape(firstName), floodSecond, floodInfoCount, current, punishment);
        SendMessage notification = new SendMessage();
        notification.setChatId(groupId);
        notification.setText(text);
        notification.setParseMode(ParseMode.HTML);
        timerDelete.sendTimedMessage(sender, notification, 20);
    }

    private static int nextFloodCount(BotRecord record) {
        return record == null || record.getFloodcount() == null ? 1 : record.getFloodcount() + 1;
    }

    private static String punishmentLabel(int count) {
        switch (count) {
            case 1: return "警告";
            case 2: return "禁言 10 分钟";
            case 3: return "禁言 1 小时";
            default: return "永久禁言";
        }
    }
}
