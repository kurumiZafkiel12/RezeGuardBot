package top.rezeguard.utils;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 处罚申诉闭环:
 * 被处罚用户点"申诉"→ 群内生成管理员裁决消息 → 管理员点同意(解禁+计数清零)或拒绝。
 * 申诉通过会同时清零 violationcount/normalcount,否则永久禁言闸门会继续拦截。
 */
@Slf4j
@Component
public class AppealService {

    private static final long APPEAL_EXPIRE_MILLIS = 15 * 60 * 1000L;
    private static final int APPEAL_MESSAGE_TTL_SECONDS = 900;

    /**
     * key: groupId_userId -> 提交时间戳,防止重复刷申诉按钮。
     */
    private final ConcurrentHashMap<String, Long> pendingAppeals = new ConcurrentHashMap<>();

    @Autowired
    private BotRecordService botRecordService;

    @Autowired
    private RestrictOrUnrestrictUser restrictOrUnrestrictUser;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private TimerDelete timerDelete;

    @Autowired
    private AdminList adminList;

    /**
     * 处理 "appealReq_<gid>_<uid>" 回调:任何群成员可点击,生成管理员裁决消息。
     */
    public void handleAppealReq(AbsSender sender, Update update, AnswerCallbackQuery answer) throws TelegramApiException {
        CallbackQuery callbackQuery = update.getCallbackQuery();
        String[] parts = callbackQuery.getData().split("_", 3);
        if (parts.length < 3) {
            answer.setText("无效的申诉数据");
            sender.execute(answer);
            return;
        }
        String groupId = parts[1];
        String userId = parts[2];
        String key = groupId + "_" + userId;
        Long since = pendingAppeals.get(key);
        if (since != null && System.currentTimeMillis() - since < APPEAL_EXPIRE_MILLIS) {
            answer.setText("该用户已有待处理的申诉,请等待管理员处理");
            sender.execute(answer);
            return;
        }
        pendingAppeals.put(key, System.currentTimeMillis());

        BotRecord record = botRecordService.selBotRecordByGidAndUid(groupId, userId);
        int violationCount = (record == null || record.getViolationcount() == null) ? 0 : record.getViolationcount();
        int normalCount = (record == null || record.getNormalcount() == null) ? 0 : record.getNormalcount();
        String firstName = callbackQuery.getFrom().getFirstName();
        String userName = callbackQuery.getFrom().getUserName();

        String safeFirstName = ManagementMenu.escape(firstName);
        String safeUserName = ManagementMenu.escape(userName);

        String text = "🛡️ <b>申诉请求</b>\n" +
                String.format("用户 <b><a href=\"tg://user?id=%s\">%s</a></b> 对AI审核处罚提出申诉。\n", userId, safeFirstName) +
                String.format("<b>违规用户UserID为：<a href=\"tg://user?id=%s\">%s</a></b>\n", userId, userId) +
                String.format("违规计数:%d 次 | 正常计数:%d 次\n", violationCount, normalCount) +
                (userName == null || userName.isEmpty() ? "" : "用户名:@" + safeUserName + "\n") +
                "请管理员核对后在下方选择处理结果(本消息15分钟后自动清理)。";

        InlineKeyboardButton approve = InlineKeyboardButton.builder()
                .text("✅同意申诉")
                .callbackData("adminAppealYes_" + groupId + "_" + userId)
                .build();
        InlineKeyboardButton reject = InlineKeyboardButton.builder()
                .text("❌拒绝申诉")
                .callbackData("adminAppealNo_" + groupId + "_" + userId)
                .build();

        SendMessage appealMessage = new SendMessage();
        appealMessage.setChatId(groupId);
        appealMessage.setText(text);
        appealMessage.setParseMode(ParseMode.HTML);
        appealMessage.setReplyMarkup(InlineKeyboardMarkup.builder()
                .keyboard(Collections.singletonList(Collections.singletonList(approve)))
                .keyboardRow(List.of(reject))
                .build());
        timerDelete.sendTimedMessage(sender, appealMessage, APPEAL_MESSAGE_TTL_SECONDS);

        auditLogService.record(groupId, userId, "APPEAL_SUBMITTED", "用户提交申诉", null, null);
        answer.setText("申诉已提交,等待管理员处理");
        sender.execute(answer);
    }

    /**
     * 处理 "adminAppealYes_<gid>_<uid>":仅管理员可操作,解禁 + 计数清零。
     */
    public void handleAppealYes(AbsSender sender, Update update, AnswerCallbackQuery answer) throws TelegramApiException {
        if (!isAdminCallback(sender, update, answer)) {
            return;
        }
        String[] parts = update.getCallbackQuery().getData().split("_", 3);
        String groupId = parts[1];
        String userId = parts[2];

        if (!restrictOrUnrestrictUser.unrestrictUser(sender, Long.valueOf(userId), groupId)) {
            answer.setText("暂时无法确认解除限制，请重试或联系管理员。");
            sender.execute(answer);
            return;
        }
        BotRecord zeroRecord = new BotRecord();
        zeroRecord.setViolationcount(0);
        zeroRecord.setNormalcount(0);
        boolean cleared = botRecordService.updateRecordByGidAndUid(groupId, userId, zeroRecord);
        if (!cleared) {
            log.warn("Appeal unrestrict succeeded but DB reset failed: groupId={}, userId={}", groupId, userId);
            auditLogService.record(groupId, userId, "APPEAL_APPROVED_DB_FAILED", "管理员同意申诉已解禁,但数据库计数清零失败", null, null);
            answer.setText("已解除限制，但违规计数清零失败，请重试或检查数据库。");
            sender.execute(answer);
            return;
        }
        pendingAppeals.remove(groupId + "_" + userId);

        auditLogService.record(groupId, userId, "APPEAL_APPROVED", "管理员同意申诉,解禁并清零计数", null, null);
        editAppealMessage(sender, update, "✅ 申诉通过:已解除发言限制,违规计数已清零。");
        answer.setText("已解禁并清零违规计数");
        sender.execute(answer);
    }

    /**
     * 处理 "adminAppealNo_<gid>_<uid>":仅管理员可操作,维持处罚。
     */
    public void handleAppealNo(AbsSender sender, Update update, AnswerCallbackQuery answer) throws TelegramApiException {
        if (!isAdminCallback(sender, update, answer)) {
            return;
        }
        String[] parts = update.getCallbackQuery().getData().split("_", 3);
        String groupId = parts[1];
        String userId = parts[2];
        pendingAppeals.remove(groupId + "_" + userId);

        auditLogService.record(groupId, userId, "APPEAL_REJECTED", "管理员拒绝申诉,维持处罚", null, null);
        editAppealMessage(sender, update, "❌ 申诉被拒绝:维持原处罚决定。");
        answer.setText("已拒绝申诉");
        sender.execute(answer);
    }

    private boolean isAdminCallback(AbsSender sender, Update update, AnswerCallbackQuery answer) throws TelegramApiException {
        CallbackQuery callbackQuery = update.getCallbackQuery();
        String[] target = callbackQuery.getData().split("_", -1);
        if (target.length != 3 || callbackQuery.getMessage() == null
                || !target[1].equals(callbackQuery.getMessage().getChatId().toString())
                || !target[2].matches("[1-9][0-9]{0,18}")) {
            answer.setText("无效的申诉数据，请重新打开原群消息。");
            sender.execute(answer);
            return false;
        }
        try {
            Long.parseLong(target[2]);
        } catch (NumberFormatException e) {
            answer.setText("无效的申诉数据，请重新打开原群消息。");
            sender.execute(answer);
            return false;
        }
        String chatId = callbackQuery.getMessage().getChatId().toString();
        try {
            ChatMember member = sender.execute(org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember
                    .builder().chatId(chatId).userId(callbackQuery.getFrom().getId()).build());
            if (member instanceof org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner
                    || member instanceof org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator) {
                return true;
            }
        } catch (TelegramApiException e) {
            answer.setText("暂时无法核验管理权限，请重试。");
            sender.execute(answer);
            return false;
        }
        answer.setText("❌你无权执行该操作！");
        sender.execute(answer);
        return false;
    }

    private void editAppealMessage(AbsSender sender, Update update, String newText) throws TelegramApiException {
        CallbackQuery callbackQuery = update.getCallbackQuery();
        EditMessageText edit = new EditMessageText();
        edit.setChatId(callbackQuery.getMessage().getChatId().toString());
        edit.setMessageId(callbackQuery.getMessage().getMessageId());
        edit.setText(newText);
        edit.setParseMode(ParseMode.HTML);
        edit.setReplyMarkup(new InlineKeyboardMarkup(new ArrayList<>()));
        sender.execute(edit);
    }
}
