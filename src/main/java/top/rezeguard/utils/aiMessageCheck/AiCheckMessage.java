package top.rezeguard.utils.aiMessageCheck;

import cn.hutool.core.util.StrUtil;
import com.alibaba.fastjson2.JSONObject;
import com.unfbx.chatgpt.entity.chat.ChatChoice;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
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
import top.rezeguard.utils.CheckUser;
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
    private CheckUser checkUser;

    @Autowired
    private AiRateLimiter aiRateLimiter;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private GlobalBanService globalBanService;

    public void checkMessage(AbsSender sender, Update update) throws TelegramApiException {
        String groupId = update.getMessage().getChatId().toString();
        String userId = update.getMessage().getFrom().getId().toString();
        Integer messageId = update.getMessage().getMessageId();
        String firstName = update.getMessage().getFrom().getFirstName();
        String userName = StrUtil.concat(true, firstName, update.getMessage().getFrom().getLastName());
        String content = userName + "," + update.getMessage().getText();
        List<KeywordsFormat> keywordsFormatList = matchList.createBanKeyDeleteOptionList(update);
        if (keywordsFormatList != null) {
            if (messageHandle.processUserMessage(sender, update, keywordsFormatList)) {
                return;
            }
        }
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(groupId);
        if (groupInfoWithBLOBs != null && "open".equals(groupInfoWithBLOBs.getAiflag()) && StringUtils.hasText(content)) {
            // 管理员豁免AI审核(关键词规则仍然生效)
            if (checkUser.isGroupAdmin(sender, update)) {
                return;
            }
            contentAiOption(sender, groupId, userId, firstName, messageId, content);
        }
    }

    public void contentAiOption(AbsSender sender, String groupId, String userId, String firstName, Integer messageId, String content) {
        BotRecord botRecord = botRecordService.selBotRecordByGidAndUid(groupId, userId);
        if (botRecord == null) {
            return;
        }
        try {
            if (violationGate(sender, groupId, userId, firstName, messageId, botRecord, "text")) {
                return;
            }
            if (botRecord.getNormalcount() != null && botRecord.getNormalcount() >= 5) {
                return;
            }
            if (!aiRateLimiter.tryAcquire(AiRateLimiter.Channel.TEXT, userId, groupId)) {
                log.warn("AI审核限流,跳过本次文本检测: groupId={}, userId={}", groupId, userId);
                return;
            }
            List<ChatChoice> list;
            try {
                list = openAiApiService.getOpenAiAnalyzeResult(content);
            } finally {
                aiRateLimiter.release(AiRateLimiter.Channel.TEXT);
            }
            if (!list.isEmpty()) {
                if (list.get(0).getMessage() == null || !StringUtils.hasText(list.get(0).getMessage().getContent())) {
                    log.warn("AI检测返回内容为空，跳过本次检测。");
                    return;
                }
                JSONObject jsonObject;
                try {
                    jsonObject = JSONObject.parseObject(list.get(0).getMessage().getContent());
                } catch (Exception e) {
                    log.warn("AI检测返回内容不是合法JSON，跳过本次检测。返回内容：{}", list.get(0).getMessage().getContent(), e);
                    return;
                }
                Integer spamChance = jsonObject.getInteger("spamChance");
                String spamReason = jsonObject.getString("spamReason");
                if (spamChance == null) {
                    log.warn("AI检测返回JSON缺少spamChance，跳过本次检测。返回内容：{}", jsonObject);
                    return;
                }
                handleAiVerdict(sender, groupId, userId, firstName, messageId, botRecord, content,
                        spamChance, spamReason, list.get(0).getMessage().getContent(), "text");
            }
        } catch (TelegramApiException e) {
            log.error("AI文本审核处理异常: groupId={}, userId={}", groupId, userId, e);
        }
    }

    /**
     * 违规计数≥5的预判闸门:直接永久禁言并通知(带申诉按钮)。返回 true 表示已拦截。
     */
    public boolean violationGate(AbsSender sender, String groupId, String userId, String firstName, Integer messageId,
                                 BotRecord botRecord, String source) throws TelegramApiException {
        if (botRecord.getViolationcount() == null || botRecord.getViolationcount() < 5) {
            return false;
        }
        SendMessage notification = buildViolationLimitNotification(groupId, userId, firstName);
        timerDelete.deleteMessageImmediatelyAndNotifyAfterDelay(sender, notification, groupId, messageId, Long.valueOf(userId), 90);
        restrictOrUnrestrictUser.restrictUser(sender, Long.valueOf(userId), groupId, 0L);
        auditLogService.record(groupId, userId, "AI_VIOLATION_LIMIT", "违规计数达上限,永久限制发言(" + source + ")", null, messageId);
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
        BotRecord botRecord1 = new BotRecord();
        if (spamChance >= 6) {
            String actionLabel = "media".equals(source) ? "发送违规媒体" : "发送违规词";
            String text = String.format("用户 <b><a href=\"tg://user?id=%s\">%s</a></b> 已被AI检测%s，判断原因如下：\n<tg-spoiler>%s</tg-spoiler>", userId, firstName, actionLabel, spamReason);
            String otherText = String.format("<b>违规用户UserID为：<a href=\"tg://user?id=%s\">%s</a></b>", userId, userId);
            SendMessage notification = new SendMessage();
            notification.setChatId(groupId);
            notification.setText(text + "\n" + otherText);
            notification.setParseMode(ParseMode.HTML);
            notification.setReplyMarkup(buildAppealMarkup(groupId, userId));
            timerDelete.deleteMessageImmediatelyAndNotifyAfterDelay(sender, notification, groupId, messageId, Long.valueOf(userId), 90);
            botRecord1.setViolationcount(botRecord.getViolationcount() + 1);
            auditLogService.record(groupId, userId, "AI_" + source.toUpperCase() + "_DELETE", spamReason, modelReply, messageId);
        } else if ("text".equals(source)) {
            Integer count = botRecord.getNormalcount();
            botRecord1.setNormalcount(count == null ? 1 : count + 1);
        }
        botRecord1.setLastmessage(content);
        botRecordService.updateRecordByGidAndUid(groupId, userId, botRecord1);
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
