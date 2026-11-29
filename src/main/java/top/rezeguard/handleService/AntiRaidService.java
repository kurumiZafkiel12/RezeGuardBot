package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.groupadministration.CreateChatInviteLink;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.AdminList;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Anti-Raid 防轰炸:
 * 滑窗统计入群事件,短时间大量进群判定为 raid → 自动创建"审批制"邀请链接并告警,
 * raid 模式期间新成员直接限制发言等待管理员审批,管理员可一键解除。
 * 配置:groupinfo.antiraidflag(open/close) + antiraidsetting("秒,人数",默认 "60,5")。
 */
@Slf4j
@Service
public class AntiRaidService {

    private static final String DEFAULT_SETTING = "60,5";
    private static final long DEFAULT_WINDOW_SECONDS = 60;
    private static final int DEFAULT_THRESHOLD = 5;

    /**
     * raid 触发后模式持续时间(分钟)。
     */
    private static final int RAID_ACTIVE_MINUTES = 30;

    private static final int ALERT_TTL_SECONDS = RAID_ACTIVE_MINUTES * 60;

    /**
     * 每群入群时间滑窗:gid -> Deque<Instant>。
     */
    private final ConcurrentHashMap<String, Deque<Instant>> joinWindows = new ConcurrentHashMap<>();

    /**
     * raid 模式生效截止时间:gid -> Instant。
     */
    private final ConcurrentHashMap<String, Instant> raidActiveUntil = new ConcurrentHashMap<>();

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private RestrictOrUnrestrictUser restrictOrUnrestrictUser;

    @Autowired
    private TimerDelete timerDelete;

    @Autowired
    private AdminList adminList;

    @Autowired
    private AuditLogService auditLogService;

    /**
     * chat_member 入群事件入口:统计滑窗并判断是否触发 raid。
     */
    public void checkRaid(AbsSender sender, Update update) throws TelegramApiException {
        ChatMember member = update.getChatMember().getNewChatMember();
        if (member.getUser() == null || Boolean.TRUE.equals(member.getUser().getIsBot())) {
            return;
        }
        String groupId = update.getChatMember().getChat().getId().toString();
        GroupInfoWithBLOBs groupInfo = groupInfoService.selAllByGroupId(groupId);
        if (groupInfo == null || !"open".equals(groupInfo.getAntiraidflag())) {
            return;
        }
        long windowSeconds = DEFAULT_WINDOW_SECONDS;
        int threshold = DEFAULT_THRESHOLD;
        String setting = groupInfo.getAntiraidsetting();
        if (StringUtils.hasText(setting) && setting.contains(",")) {
            try {
                windowSeconds = Long.parseLong(setting.split(",")[0].trim());
                threshold = Integer.parseInt(setting.split(",")[1].trim());
            } catch (NumberFormatException e) {
                log.warn("antiraidsetting 配置非法,使用默认值: {}", setting);
            }
        }
        Instant now = Instant.now();
        Deque<Instant> window = joinWindows.computeIfAbsent(groupId, k -> new ArrayDeque<>());
        boolean raidTriggered;
        synchronized (window) {
            window.addLast(now);
            Iterator<Instant> it = window.iterator();
            while (it.hasNext()) {
                if (Duration.between(it.next(), now).getSeconds() > windowSeconds) {
                    it.remove();
                } else {
                    break;
                }
            }
            raidTriggered = window.size() >= threshold && !isRaidActive(groupId);
        }
        if (raidTriggered) {
            triggerRaidMode(sender, groupId, threshold, windowSeconds);
        }
    }

    public boolean isRaidActive(String groupId) {
        Instant until = raidActiveUntil.get(groupId);
        if (until == null) {
            return false;
        }
        if (Instant.now().isAfter(until)) {
            raidActiveUntil.remove(groupId);
            return false;
        }
        return true;
    }

    /**
     * raid 模式期间的入群处理:直接永久限制发言等待管理员审批,替代常规验证码流程。
     */
    public void handleJoinDuringRaid(AbsSender sender, Update update) throws TelegramApiException {
        ChatMember member = update.getChatMember().getNewChatMember();
        Long userId = member.getUser().getId();
        String firstName = member.getUser().getFirstName();
        String groupId = update.getChatMember().getChat().getId().toString();
        restrictOrUnrestrictUser.restrictUser(sender, userId, groupId, 0L);
        auditLogService.record(groupId, userId.toString(), "RAID_JOIN_RESTRICT", "Anti-Raid模式生效中,新成员已被限制", null, null);
        String text = String.format("⛔ <b>Anti-Raid 模式生效中</b>\n新成员 <b><a href=\"tg://user?id=%d\">%s</a></b> 已被自动限制发言，请管理员审批。", userId, firstName);
        SendMessage notification = new SendMessage();
        notification.setChatId(groupId);
        notification.setText(text);
        notification.setParseMode(ParseMode.HTML);
        timerDelete.sendTimedMessage(sender, notification, 90);
    }

    /**
     * 触发 raid:创建审批制邀请链接 + 发告警(带一键解除按钮)。
     */
    private void triggerRaidMode(AbsSender sender, String groupId, int threshold, long windowSeconds) throws TelegramApiException {
        raidActiveUntil.put(groupId, Instant.now().plusSeconds(RAID_ACTIVE_MINUTES * 60));
        auditLogService.record(groupId, null, "RAID_TRIGGERED",
                String.format("%d秒内%d人进群,自动进入Anti-Raid模式", windowSeconds, threshold), null, null);
        log.warn("触发Anti-Raid: groupId={}, {}人/{}秒", groupId, threshold, windowSeconds);

        String inviteUrl = createJoinRequestInviteLink(sender, groupId);

        SendMessage alert = new SendMessage();
        alert.setChatId(groupId);
        StringBuilder text = new StringBuilder("🚨 <b>Anti-Raid 已自动触发</b>\n")
                .append(String.format("检测到 <b>%d 秒内 %d 人</b> 短时间集中进群。\n", windowSeconds, threshold))
                .append(String.format("未来 <b>%d 分钟</b> 内新成员将被自动限制发言，等待管理员审批。\n", RAID_ACTIVE_MINUTES));
        if (inviteUrl != null) {
            text.append("已生成审批制邀请链接,请管理员将其设为群入群链接:");
        }
        alert.setText(text.toString());
        alert.setParseMode(ParseMode.HTML);

        InlineKeyboardButton offButton = InlineKeyboardButton.builder()
                .text("🔓解除Anti-Raid")
                .callbackData("raidOff_" + groupId)
                .build();
        java.util.List<java.util.List<InlineKeyboardButton>> keyboard = new ArrayList<>();
        keyboard.add(Collections.singletonList(offButton));
        if (inviteUrl != null) {
            keyboard.add(Collections.singletonList(
                    InlineKeyboardButton.builder().text("📋审批制邀请链接").url(inviteUrl).build()));
        }
        alert.setReplyMarkup(new InlineKeyboardMarkup(keyboard));
        timerDelete.sendTimedMessage(sender, alert, ALERT_TTL_SECONDS);
    }

    private String createJoinRequestInviteLink(AbsSender sender, String groupId) {
        try {
            CreateChatInviteLink createLink = CreateChatInviteLink.builder()
                    .chatId(groupId)
                    .name("Anti-Raid 审批制链接")
                    .createsJoinRequest(true)
                    .build();
            return sender.execute(createLink).getInviteLink();
        } catch (Exception e) {
            log.error("创建审批制邀请链接失败: groupId={}", groupId, e);
            return null;
        }
    }

    /**
     * 处理 "raidOff_<gid>" 回调:仅管理员,解除 raid 模式。
     */
    public void handleRaidOff(AbsSender sender, Update update, AnswerCallbackQuery answer) throws TelegramApiException {
        CallbackQuery callbackQuery = update.getCallbackQuery();
        String groupId = callbackQuery.getData().substring("raidOff_".length());
        boolean isAdmin = "GroupAnonymousBot".equals(callbackQuery.getFrom().getUserName());
        if (!isAdmin) {
            for (ChatMember admin : adminList.getAdmins(sender, groupId)) {
                if (admin.getUser().getId().equals(callbackQuery.getFrom().getId())) {
                    isAdmin = true;
                    break;
                }
            }
        }
        if (!isAdmin) {
            answer.setText("❌你无权执行该操作！");
            sender.execute(answer);
            return;
        }
        raidActiveUntil.remove(groupId);
        auditLogService.record(groupId, null, "RAID_LIFTED", "管理员解除Anti-Raid模式", null, null);
        EditMessageText edit = new EditMessageText();
        edit.setChatId(groupId);
        edit.setMessageId(callbackQuery.getMessage().getMessageId());
        edit.setText("✅ Anti-Raid 模式已解除,新成员恢复正常入群流程。");
        edit.setParseMode(ParseMode.HTML);
        edit.setReplyMarkup(new InlineKeyboardMarkup(new ArrayList<>()));
        sender.execute(edit);
        answer.setText("已解除Anti-Raid模式");
        sender.execute(answer);
    }
}
