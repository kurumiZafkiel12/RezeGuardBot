package top.rezeguard.utils.aiMessageCheck;

import com.alibaba.fastjson2.JSONObject;
import com.unfbx.chatgpt.entity.chat.ChatChoice;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.springframework.web.util.HtmlUtils;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.handleService.AiRateLimiter;
import top.rezeguard.handleService.MessageHandle;
import top.rezeguard.handleService.OpenAiApiService;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GlobalBanService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.MatchList;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.util.Collections;
import java.util.List;

@Slf4j
@Component
public class AiCheckMessage {

    @Autowired
    private TimerDelete timerDelete;

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private MatchList matchList;

    @Autowired
    private MessageHandle messageHandle;

    @Autowired
    private BotRecordService botRecordService;

    @Autowired
    private RestrictOrUnrestrictUser restrictOrUnrestrictUser;

    @Autowired
    private OpenAiApiService openAiApiService;

    @Autowired
    private AiRateLimiter aiRateLimiter;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private GlobalBanService globalBanService;

    @Autowired
    private AuditStatus status;

    public boolean checkLocalRules(AbsSender sender, Update update) throws TelegramApiException {
        List<KeywordsFormat> rules = matchList.createBanKeyDeleteOptionList(update);
        return rules != null && messageHandle.processUserMessage(sender, update, rules);
    }

    public void reviewText(AbsSender sender, String groupId, String userId, String firstName,
                           List<Integer> messageIds, String content, BotRecord botRecord, String source) throws TelegramApiException {
        if ("text".equals(source) && botRecord.getNormalcount() != null && botRecord.getNormalcount() >= 5) {
            status.record(groupId, AuditStatus.Outcome.TRUSTED);
            return;
        }
        if (!aiRateLimiter.tryAcquire(AiRateLimiter.Channel.TEXT, userId, groupId)) {
            status.record(groupId, AuditStatus.Outcome.RATE_LIMIT);
            return;
        }
        List<ChatChoice> choices;
        try {
            choices = openAiApiService.getOpenAiAnalyzeResult(content);
        } finally {
            aiRateLimiter.release(AiRateLimiter.Channel.TEXT);
        }
        if (choices == null || choices.isEmpty() || choices.get(0).getMessage() == null) {
            status.record(groupId, AuditStatus.Outcome.INVALID_RESULT);
            return;
        }
        String reply = choices.get(0).getMessage().getContent();
        Integer spamChance;
        String reason;
        try {
            JSONObject verdict = JSONObject.parseObject(reply);
            spamChance = verdict.getInteger("spamChance");
            reason = verdict.getString("spamReason");
            if (spamChance == null || spamChance < 0 || spamChance > 10) {
                status.record(groupId, AuditStatus.Outcome.INVALID_RESULT);
                return;
            }
        } catch (RuntimeException e) {
            status.record(groupId, AuditStatus.Outcome.INVALID_RESULT);
            return;
        }
        status.record(groupId, AuditStatus.Outcome.REVIEWED);
        handleAiVerdict(sender, groupId, userId, firstName, messageIds, botRecord, content,
                spamChance, reason, reply, source);
    }

    /**
     * 违规计数≥5的预判闸门:直接永久禁言并通知(带申诉按钮)。返回 true 表示已拦截。
     */
    public boolean violationGate(AbsSender sender, String groupId, String userId, String firstName, List<Integer> messageIds,
                                 BotRecord botRecord, String source) throws TelegramApiException {
        if (botRecord.getViolationcount() == null || botRecord.getViolationcount() < 5) {
            return false;
        }
        SendMessage notification = buildViolationLimitNotification(groupId, userId, firstName);
        deleteBatch(sender, groupId, messageIds);
        timerDelete.deleteMessageImmediatelyAndNotifyAfterDelay(sender, notification, groupId, null, Long.valueOf(userId), 90);
        restrictOrUnrestrictUser.restrictUser(sender, Long.valueOf(userId), groupId, 0L);
        auditLogService.record(groupId, userId, "AI_VIOLATION_LIMIT", "违规计数达上限,永久限制发言(" + source + ")", null, messageIds.get(0));
        // 跨群联动封禁写入(群开了 globalbanflag 才写入)
        try {
            GroupInfoWithBLOBs gateGroupInfo = groupInfoService.selAllByGroupId(groupId);
            if (gateGroupInfo != null && "open".equals(gateGroupInfo.getGlobalbanflag())) {
                globalBanService.addGlobalBan(userId, "AI审核违规累计5次,永久限制发言", groupId);
            }
        } catch (Exception e) {
            log.warn("联动封禁写入失败: groupId={}, userId={}", groupId, userId, e);
        }
        return true;
    }

    /**
     * 共享的 AI 判定执行:违规→删消息+通知(带申诉按钮)+违规计数+审计;正常文字→文字信任计数+1。
     * 文本链与多模态媒体链共用。
     */
    public void handleAiVerdict(AbsSender sender, String groupId, String userId, String firstName, Integer messageId,
                                BotRecord botRecord, String content, Integer spamChance, String spamReason,
                                String modelReply, String source) throws TelegramApiException {
        handleAiVerdict(sender, groupId, userId, firstName, Collections.singletonList(messageId), botRecord,
                content, spamChance, spamReason, modelReply, source);
    }

    public void handleAiVerdict(AbsSender sender, String groupId, String userId, String firstName,
                                List<Integer> messageIds, BotRecord botRecord, String content, Integer spamChance,
                                String spamReason, String modelReply, String source) throws TelegramApiException {
        BotRecord botRecord1 = new BotRecord();
        if (spamChance >= 6) {
            String actionLabel = "media".equals(source) ? "发送违规媒体" : "发送违规词";
            String text = String.format("用户 <b><a href=\"tg://user?id=%s\">%s</a></b> 已被AI检测%s，判断原因如下：\n<tg-spoiler>%s</tg-spoiler>", userId, HtmlUtils.htmlEscape(firstName), actionLabel, HtmlUtils.htmlEscape(spamReason == null ? "" : spamReason));
            String otherText = String.format("<b>违规用户UserID为：<a href=\"tg://user?id=%s\">%s</a></b>", userId, userId);
            SendMessage notification = new SendMessage();
            notification.setChatId(groupId);
            notification.setText(text + "\n" + otherText);
            notification.setParseMode(ParseMode.HTML);
            notification.setReplyMarkup(buildAppealMarkup(groupId, userId));
            boolean deleted = deleteBatch(sender, groupId, messageIds);
            if (deleted) {
                timerDelete.deleteMessageImmediatelyAndNotifyAfterDelay(sender, notification, groupId, null, Long.valueOf(userId), 90);
                Integer count = botRecord.getViolationcount();
                botRecord1.setViolationcount(count == null ? 1 : count + 1);
                auditLogService.record(groupId, userId, "AI_" + source.toUpperCase() + "_DELETE", spamReason, modelReply, messageIds.get(0));
            }
        } else if ("text".equals(source)) {
            Integer count = botRecord.getNormalcount();
            botRecord1.setNormalcount(count == null ? 1 : count + 1);
        }
        botRecord1.setLastmessage(content);
        botRecordService.updateRecordByGidAndUid(groupId, userId, botRecord1);
    }

    private boolean deleteBatch(AbsSender sender, String groupId, List<Integer> messageIds) {
        boolean deleted = false;
        for (Integer messageId : messageIds) {
            try {
                if (Boolean.TRUE.equals(sender.execute(new DeleteMessage(groupId, messageId)))) {
                    status.record(groupId, AuditStatus.Outcome.DELETED);
                    deleted = true;
                } else {
                    status.record(groupId, AuditStatus.Outcome.DELETE_REJECTED);
                }
            } catch (TelegramApiRequestException e) {
                status.record(groupId, deletionFailure(e.getErrorCode(), e.getApiResponse()));
            } catch (TelegramApiException e) {
                status.record(groupId, AuditStatus.Outcome.DELETE_ERROR);
            }
        }
        return deleted;
    }

    static AuditStatus.Outcome deletionFailure(Integer code, String response) {
        if (Integer.valueOf(429).equals(code)) return AuditStatus.Outcome.DELETE_RATE_LIMIT;
        String description = response == null ? "" : response.toLowerCase(java.util.Locale.ROOT);
        if (Integer.valueOf(403).equals(code) || description.contains("not enough rights")
                || description.contains("administrator rights")) return AuditStatus.Outcome.DELETE_FORBIDDEN;
        if (description.contains("message to delete not found") || description.contains("message can't be deleted")) {
            return AuditStatus.Outcome.DELETE_MISSING;
        }
        return AuditStatus.Outcome.DELETE_ERROR;
    }

    private SendMessage buildViolationLimitNotification(String groupId, String userId, String firstName) {
        String text = String.format("用户 <b><a href=\"tg://user?id=%s\">%s</a></b> 已被AI检测违规超过5次，永久限制发言！", userId, firstName);
        String otherText = String.format("<b>违规用户UserID为：<a href=\"tg://user?id=%s\">%s</a></b>", userId, userId);
        SendMessage notification = new SendMessage();
        notification.setChatId(groupId);
        notification.setText(text + "\n" + otherText);
        notification.setParseMode(ParseMode.HTML);
        notification.setReplyMarkup(buildAppealMarkup(groupId, userId));
        return notification;
    }

    private InlineKeyboardMarkup buildAppealMarkup(String groupId, String userId) {
        InlineKeyboardButton appealButton = InlineKeyboardButton.builder()
                .text("🛡️申请人工申诉")
                .callbackData("appealReq_" + groupId + "_" + userId)
                .build();
        return InlineKeyboardMarkup.builder()
                .keyboard(Collections.singletonList(Collections.singletonList(appealButton)))
                .build();
    }

}
