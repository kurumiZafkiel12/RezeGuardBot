package top.rezeguard.handleService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.send.SendVideo;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.TimerDelete;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class MessageHandle {

    @Autowired
    private TimerDelete timerDelete;

    @Autowired
    private SendContent sendContent;

    @Autowired private ModerationRules moderationRules;
    @Autowired private ModerationDryRun dryRun;
    @Autowired private CheckUser checkUser;

    public boolean processUserMessage(AbsSender sender, Update update, List<KeywordsFormat> keywordsList) throws TelegramApiException {
        Message message = update.getMessage();
        String content = message.hasText() ? message.getText() : message.getCaption();
        String messageText = content == null ? "" : content;
        StringBuilder buttonBuilder = new StringBuilder();
        if (update.getMessage().getReplyMarkup() != null) {
            update.getMessage().getReplyMarkup().getKeyboard().forEach(i-> buttonBuilder.append(i.get(0).getText()).append("\n"));
        }
        String buttonText = "" + buttonBuilder;
        Long userId = message.getFrom() == null ? null : message.getFrom().getId();
        if (userId == null || message.getSenderChat() != null) return false;

        // 如果消息文本为null，直接返回，不做处理
        if (!StringUtils.hasText(messageText) && !StringUtils.hasText(buttonText)) {
            return true;
        }

        for (KeywordsFormat keywordFormat : keywordsList) {
            Map<String, String> currentMap = keywordFormat.getRuleMap();
            String regex = keywordFormat.getRegex();
            Pattern pattern = Pattern.compile(regex);

            if (currentMap.containsKey("DelWelcome") || currentMap.containsKey("DelIntoGroupBan") || currentMap.containsKey("crontabOption")) {
                //不执行任何操作
            } else if (currentMap.containsKey("DeleteAfterXSeconds")) {
                if (pattern.matcher(messageText).find() || (StringUtils.hasText(buttonText) && pattern.matcher(buttonText).find())) {
                    String group = message.getChatId().toString();
                    if (moderationRules.observing(group)) {
                        moderationRules.observed(group, userId.toString(), message.getMessageId(), "旧关键词删除规则");
                        return false;
                    }
                    int deleteAfterXSeconds = Integer.parseInt(currentMap.get("DeleteAfterXSeconds"));

                    if (dryRun != null && dryRun.enabled(group)) {
                        if (!checkUser.isGroupAdmin(sender, update)) {
                            String action = deleteAfterXSeconds == 0 ? "删除消息" : deleteAfterXSeconds + " 秒后删除消息";
                            dryRun.record(group, userId, message.getMessageId(), "旧关键词删除规则", action);
                        }
                        return true;
                    }
                    if (deleteAfterXSeconds == 0) {
                        // 立即删除
                        timerDelete.deleteMessageImmediately(sender, update);
                    } else {
                        // 使用timer删除
                        timerDelete.deleteMessageAfterDelay(sender, update, deleteAfterXSeconds,
                                () -> dryRun != null && dryRun.preview(message, "旧关键词删除规则", "删除已排程的消息"));
                    }

                    if (currentMap.containsKey("DeleteReplyAfterYSeconds")) {
                        String text = String.format("<b>违规用户UserID为：<a href=\"tg://user?id=%d\">%s</a></b>", userId, userId);
                        keywordFormat.setReplyText(keywordFormat.getReplyText() + "\n" + text);
                        int deleteReplyAfterYSeconds = Integer.parseInt(currentMap.get("DeleteReplyAfterYSeconds"));
                        if (deleteReplyAfterYSeconds == 0) {
                            // 立即删除reply
                            timerDelete.sendAndDeleteMessageImmediately(sender, (SendMessage) sendContent.createResponseMessage(update, keywordFormat, "html"));
                        } else {
                            // 使用timer删除reply
                            timerDelete.sendTimedMessage(sender, (SendMessage) sendContent.createResponseMessage(update, keywordFormat, "html"), deleteReplyAfterYSeconds);
                        }
                    }
                    return true;
                }
            } else if (!update.hasEditedMessage()) {
                if (pattern.matcher(messageText).find() || (StringUtils.hasText(buttonText) && pattern.matcher(buttonText).find())) {
                    Object response = sendContent.replyToUser(update, keywordFormat, "html");
                    if (response instanceof SendMessage) {
                        sender.execute((SendMessage) response);
                    } else if (response instanceof SendVideo) {
                        sender.execute((SendVideo) response);
                    } else if (response instanceof SendPhoto) {
                        sender.execute((SendPhoto) response);
                    } else {
                        throw new RuntimeException("类型错误");
                    }
                    return true;
                }
            }
        }
        return false;
    }
}