package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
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

    private final ConcurrentHashMap<String, FloodWindow> userGroupMessages = new ConcurrentHashMap<>();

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

        FloodWindow(boolean simulating) {
            this.simulating = simulating;
        }
    }

    public static class MessageInfo {
        public final int messageId;
        public final Instant timestamp;

        public MessageInfo(int messageId, Instant timestamp) {
            this.messageId = messageId;
            this.timestamp = timestamp;
        }
    }

    public void checkFlood(AbsSender sender, Update update) throws TelegramApiException {
        String groupId = update.getMessage().getChatId().toString();
        Long userId = update.getMessage().getFrom().getId();
        String firstName = update.getMessage().getFrom().getFirstName();
        Integer messageId = update.getMessage().getMessageId();
        Instant messageTimestamp = Instant.ofEpochMilli(System.currentTimeMillis());
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(groupId);
        if (!checkUser.isGroupAdmin(sender,update) && (guardPolicy == null || !guardPolicy.isTrusted(groupId, userId)) && groupInfoWithBLOBs!=null && "open".equals(groupInfoWithBLOBs.getAntifloodflag()) && StringUtils.hasText(groupInfoWithBLOBs.getAntifloodsetting())){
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
            userGroupMessages.compute(key, (k, window) -> {
                if (window == null || window.simulating != simulating) window = new FloodWindow(simulating);
                List<MessageInfo> messages = window.messages;
                messages.add(new MessageInfo(messageId, messageTimestamp));
                // 保留最近x秒内的消息
                messages.removeIf(info -> Duration.between(info.timestamp, messageTimestamp).getSeconds() > floodSecond);
                // 检查消息数量是否超过x条
                if (messages.size() > floodInfoCount) {
                    snapshot.addAll(messages);
                    messages.clear();  // 清空消息列表，避免连续触发
                }
                return window;
            });
            if (!snapshot.isEmpty()) {
                if (simulating || (dryRun != null && dryRun.enabled(groupId))) {
                    BotRecord record = botRecordService.selBotRecordByGidAndUid(groupId, userId.toString());
                    int next = nextFloodCount(record);
                    String action = "删除 " + snapshot.size() + " 条消息，" + punishmentLabel(next);
                    dryRun.record(groupId, userId, messageId, "防刷屏 · 按当前正式累计，第 " + next + " 次触发", action);
                    return;
                }
                punishFlood(sender, groupId, userId, firstName, floodSecond, floodInfoCount, snapshot);
            }
        }
    }

    /**
     * 删除窗口内全部消息并按阶梯执行处罚。
     */
    private void punishFlood(AbsSender sender, String groupId, Long userId, String firstName,
                             int floodSecond, int floodInfoCount, List<MessageInfo> messages) throws TelegramApiException {
        for (MessageInfo info : messages) {
            try {
                sender.execute(new DeleteMessage(groupId, info.messageId));
            } catch (TelegramApiException e) {
                log.debug("删除刷屏消息失败: groupId={}, messageId={}", groupId, info.messageId);
            }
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
