package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.CaptchaManager;
import top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap;
import top.rezeguard.utils.groupCaptch.GroupMessageIdCacheMap;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * emoji 点击验证(新增,captchamode=emoji):
 * 私聊发送 3x3 表情键盘,用户点击唯一的正确表情完成验证。
 * 按钮回调只携带会话与位置索引,不直接携带答案,避免被抓包绕过。
 * 配合渐进式策略:入群时不立即禁言,未验证发言会被删除并转为禁言。
 */
@Slf4j
@Service
public class EmojiCaptchaService implements CaptchaService {

    private static final List<String> EMOJI_POOL = Collections.unmodifiableList(Arrays.asList(
            "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐨", "🐯", "🦁", "🐮",
            "🐷", "🐸", "🐵", "🐔", "🐧", "🐦", "🐤", "🦆", "🦉", "🦄", "🐝", "🐢"));

    /**
     * 进行中的 emoji 验证会话:uid|gid -> 3x3 表情网格。
     */
    private final ConcurrentHashMap<String, List<String>> activeSessions = new ConcurrentHashMap<>();

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private BotRecordService botRecordService;

    @Autowired
    private SendContent sendContent;

    @Autowired
    private CaptchaManager captchaManager;

    @Autowired
    private CaptchaManagerCacheMap captchaManagerCacheMap;

    @Autowired
    private RestrictOrUnrestrictUser restrictOrUnrestrictUser;

    @Autowired
    private TimerDelete timerDelete;

    @Autowired
    private GroupMessageIdCacheMap groupMessageIdCacheMap;

    @Autowired
    private AuditLogService auditLogService;

    @Override
    public void sendCaptcha(AbsSender sender, Update update, String chatId) throws TelegramApiException {
        Long userId = update.getMessage().getFrom().getId();
        List<String> pool = new ArrayList<>(EMOJI_POOL);
        Collections.shuffle(pool);
        List<String> grid = new ArrayList<>(pool.subList(0, 9));
        String answer = grid.get((int) (Math.random() * 9));

        String sessionKey = userId + "|" + chatId;
        activeSessions.put(sessionKey, grid);
        captchaManager.updateUserMapping(userId.toString(), chatId, answer);

        List<List<InlineKeyboardButton>> keyboard = new ArrayList<>();
        for (int row = 0; row < 3; row++) {
            List<InlineKeyboardButton> line = new ArrayList<>();
            for (int col = 0; col < 3; col++) {
                int index = row * 3 + col;
                line.add(InlineKeyboardButton.builder()
                        .text(grid.get(index))
                        .callbackData("emojiCaptcha_" + userId + "_" + index)
                        .build());
            }
            keyboard.add(line);
        }

        SendMessage sendMessage = new SendMessage();
        sendMessage.setChatId(update.getMessage().getChatId());
        sendMessage.setText(String.format("🧩 <b>emoji 点击验证</b>\n请 <b><a href=\"tg://user?id=%d\">%s</a></b> 在 <b>90秒内</b> 点击下方唯一的 <b>%s</b> 表情完成验证，超时将永久限制发言！",
                userId, update.getMessage().getChat().getFirstName(), answer));
        sendMessage.setParseMode(ParseMode.HTML);
        sendMessage.setReplyMarkup(new InlineKeyboardMarkup(keyboard));
        sender.execute(sendMessage);
    }

    @Override
    public void answerReplyhandle(AbsSender sender, Update update) throws TelegramApiException {
        sender.execute(sendContent.messageText(update, "🧩 emoji 验证模式下请直接点击验证消息中的表情按钮完成验证,无需输入文字。"));
    }

    /**
     * 处理 "emojiCaptcha_<uid>_<idx>" 点击回调。
     */
    public void handleEmojiClick(AbsSender sender, Update update, AnswerCallbackQuery answer) throws TelegramApiException {
        CallbackQuery callbackQuery = update.getCallbackQuery();
        String[] parts = callbackQuery.getData().split("_");
        if (parts.length < 3) {
            answer.setText("无效的验证数据");
            sender.execute(answer);
            return;
        }
        String userId = parts[1];
        int index = Integer.parseInt(parts[2]);
        // 回调里找不到群ID,从会话反查(该用户当前唯一活跃会话)
        String groupId = captchaManager.getGroupIdForUser(userId);
        String sessionKey = userId + "|" + groupId;

        if (!callbackQuery.getFrom().getId().toString().equals(userId)) {
            answer.setText("❌这不是你的验证");
            sender.execute(answer);
            return;
        }

        synchronized (captchaManagerCacheMap.lock(userId, groupId)) {
            List<String> grid = activeSessions.get(sessionKey);
            String correctAnswer = captchaManager.getAnswerForUser(userId);
            if (grid == null || correctAnswer == null || groupId == null || index < 0 || index >= grid.size()) {
                answer.setText("验证会话已过期,请重新点击群里的验证按钮");
                sender.execute(answer);
                return;
            }

            Integer attempt = captchaManagerCacheMap.getAttemptForUser(userId, groupId);
            Integer messageId = captchaManagerCacheMap.getMessageIdForUser(userId, groupId);
            if (messageId == null) {
                answer.setText("验证会话已过期。");
                sender.execute(answer);
                return;
            }
            if (correctAnswer.equals(grid.get(index))) {
                if (!restrictOrUnrestrictUser.unrestrictUser(sender, Long.valueOf(userId), groupId)) {
                    answer.setText("暂时无法解除限制，请重试或联系管理员。");
                    sender.execute(answer);
                    return;
                }
                activeSessions.remove(sessionKey);
                captchaManagerCacheMap.clearMappingsForUser(userId, groupId);
                captchaManager.clearMappingsForUser(userId, groupId);
                auditLogService.record(groupId, userId, "CAPTCHA_EMOJI_PASS", "emoji验证通过", null, null);
                passVerification(sender, callbackQuery, userId, groupId, messageId, answer);
            } else {
                auditLogService.record(groupId, userId, "CAPTCHA_EMOJI_FAIL", "emoji验证点错,第" + (attempt == null ? 1 : attempt + 1) + "次", null, null);
                if (attempt != null && attempt >= 1) {
                    // 渐进式模式下此时才升级为永久禁言
                    restrictOrUnrestrictUser.restrictUser(sender, Long.valueOf(userId), groupId, 0L);
                    timerDelete.deleteByMessageIdImmediately(sender, groupId, messageId);
                    activeSessions.remove(sessionKey);
                    captchaManager.clearMappingsForUser(userId, groupId);
                    captchaManagerCacheMap.clearMappingsForUser(userId, groupId);
                    SendMessage notice = new SendMessage();
                    notice.setChatId(groupId);
                    notice.setText(String.format("🚫 用户 <b><a href=\"tg://user?id=%s\">%s</a></b> 两次验证未通过，已永久限制发言！", userId, callbackQuery.getFrom().getFirstName()));
                    notice.setParseMode(ParseMode.HTML);
                    timerDelete.sendTimedMessage(sender, notice, 20);
                    answer.setText("未通过验证，你的机会已经用尽！");
                    sender.execute(answer);
                } else {
                    captchaManagerCacheMap.updateUserMapping(userId, groupId, (attempt == null ? 0 : attempt) + 1, messageId);
                    answer.setText("❌点错了,再试一次,只有两次机会!");
                    sender.execute(answer);
                }
            }
        }
    }

    private void passVerification(AbsSender sender, CallbackQuery callbackQuery, String userId, String groupId,
                                  Integer messageId, AnswerCallbackQuery answer) throws TelegramApiException {
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(groupId);
        botRecordService.addUserRecord(groupId, userId, String.valueOf(System.currentTimeMillis()));
        if (callbackQuery.getMessage() != null) {
            EditMessageText edit = new EditMessageText();
            edit.setChatId(callbackQuery.getMessage().getChatId().toString());
            edit.setMessageId(callbackQuery.getMessage().getMessageId());
            edit.setText("✅ 验证通过，现在你可以在群里自由发言了!");
            sender.execute(edit);
        }

        if (groupInfoWithBLOBs != null && "open".equals(groupInfoWithBLOBs.getIntogroupwelcomeflag())) {
            if (groupMessageIdCacheMap.getMapSize() > 0) {
                groupMessageIdCacheMap.deleteAllMessage(sender, groupId);
            }
            if (StringUtils.hasText(groupInfoWithBLOBs.getKeywords()) && groupInfoWithBLOBs.getKeywords().contains("&&welcome=")) {
                List<KeywordsFormat> keywordsFormatList = Arrays.stream(groupInfoWithBLOBs.getKeywords().split("\\n{2,}"))
                        .map(String::trim)
                        .map(KeywordsFormat::new)
                        .collect(Collectors.toList());
                for (KeywordsFormat keywordFormat : keywordsFormatList) {
                    Map<String, String> currentMap = keywordFormat.getRuleMap();
                    if (currentMap.containsKey("DelWelcome")) {
                        KeywordsFormat newKeyFormat = new KeywordsFormat();
                        newKeyFormat.setKeywordsButtons(keywordFormat.getKeywordsButtons());
                        String text = keywordFormat.getReplyText()
                                .replaceAll("@userId", String.format("<b><a href=\"tg://user?id=%s\">%s</a></b>", userId, callbackQuery.getFrom().getFirstName()))
                                .replaceAll("@groupName", String.format("<b>%s</b>", groupInfoWithBLOBs.getGroupname()));
                        newKeyFormat.setReplyText(text);
                        if (keywordFormat.getVideoUrl() != null) {
                            newKeyFormat.setVideoUrl(keywordFormat.getVideoUrl());
                        } else if (keywordFormat.getPhotoUrl() != null) {
                            newKeyFormat.setPhotoUrl(keywordFormat.getPhotoUrl());
                        }
                        Object response = sendContent.createGroupMessage(groupId, newKeyFormat, "html");
                        if (keywordFormat.getPhotoUrl() != null) {
                            timerDelete.sendTimedMessage(sender, response, Integer.parseInt(currentMap.get("DelWelcome")));
                        } else if (keywordFormat.getVideoUrl() != null) {
                            timerDelete.sendTimedMessage(sender, response, Integer.parseInt(currentMap.get("DelWelcome")));
                        } else {
                            timerDelete.sendTimedMessage(sender, response, Integer.parseInt(currentMap.get("DelWelcome")));
                        }
                    }
                }
                return;
            }
        }
        String text = String.format("用户 <b><a href=\"tg://user?id=%s\">%s</a></b> 验证通过，解除群组限制！", userId, callbackQuery.getFrom().getFirstName());
        SendMessage notification = new SendMessage();
        notification.setChatId(groupId);
        notification.setText(text);
        notification.setParseMode(ParseMode.HTML);
        timerDelete.sendTimedMessage(sender, notification, 10);
        answer.setText("✅验证通过");
        sender.execute(answer);
    }
}
