package top.rezeguard.callBack.replyRuleCallBack;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.send.SendVideo;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.scheduledTasks.HandleOption;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.ReplyLegal;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Component
public class AddAutoReplyRule {

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private SendContent sendContent;

    @Autowired
    private AddRuleCacheMap addRuleCacheMap;

    @Autowired
    private ReplyLegal replyLegal;
    @Autowired
    private HandleOption handleOption;

    public void addNewRule(AbsSender sender, Update update) throws TelegramApiException {
        if (update.getMessage().getText() != null && !update.getMessage().getText().trim().isEmpty()) {
            String userId = update.getMessage().getFrom().getId().toString();
            String newRule = update.getMessage().getText().trim();
            if (replyLegal.validateRule(newRule)) {
                if ("allow".equals(addRuleCacheMap.getKeywordsFlagForUser(userId))) {
                    GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
                    String settingTimestamp = groupInfoWithBLOBs.getSettingtimestamp();
                    if (settingTimestamp != null && !settingTimestamp.isEmpty()) {
                        if (System.currentTimeMillis() - Long.parseLong(settingTimestamp) > (15 * 60 * 1000)) {
                            sender.execute(sendContent.messageText(update, "本次设置超时，请去群里重新发送/setbot"));
                            addRuleCacheMap.updateUserMapping(userId, addRuleCacheMap.getGroupIdForUser(userId), addRuleCacheMap.getGroupNameForUser(userId), "notallow", addRuleCacheMap.getAiFlagForUser(userId), addRuleCacheMap.getCrontabFlagForUser(userId));
                        } else {
                            String waitRule = UUID.randomUUID().toString() + " | " + newRule;
                            String oldContent = groupInfoWithBLOBs.getKeywords();
                            String newContent;
                            if (oldContent == null || oldContent.isEmpty()) {
                                newContent = waitRule;
                            } else {
                                if (oldContent.contains("&&welcome=") && newRule.contains("&&welcome=")) {
                                    sender.execute(sendContent.messageText(update, "欢迎词只能设置一个！"));
                                    return;
                                }
                                newContent = groupInfoWithBLOBs.getKeywords() + ("\n\n" + waitRule);
                            }
                            GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
                            groupInfoWithBLOBs1.setKeywords(newContent);
                            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                                GroupInfoWithBLOBs groupInfoWithBLOBs2 = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
                                String groupName = groupInfoWithBLOBs2.getGroupname();
                                String keyWords = groupInfoWithBLOBs2.getKeywords();
                                if (StringUtils.hasText(keyWords)) {
                                    handleOption.ruleHandle(sender, addRuleCacheMap.getGroupIdForUser(userId), groupName, keyWords);
                                }
                                Object response = sendContent.createResponseMessage(update, new KeywordsFormat(waitRule), "html");
                                transferResponse(sender, response);
                            } else {
                                KeywordsFormat failure = new KeywordsFormat();
                                failure.setReplyText(top.rezeguard.utils.ManagementMenu.header("规则设置",
                                        addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getGroupIdForUser(userId))
                                        + "保存失败，请重试。规则尚未添加。");
                                failure.setKeywordsButtons(java.util.List.of("返回规则设置##backToAutoReply"));
                                SendMessage response = (SendMessage) sendContent.createResponseMessage(update, failure, "html");
                                int messageId = sender.execute(response).getMessageId();
                                addRuleCacheMap.setSettingsMessage(update.getMessage().getFrom().getId(), messageId);
                            }
                        }
                    }

                }
            } else {
                List<String> keywordsButtons = new ArrayList<>();
                KeywordsFormat keywordsFormat = new KeywordsFormat();
                keywordsButtons.add("🔎查看使用文档$$https://github.com/kurumiZafkiel12/RezeGuardBot");
                keywordsButtons.add("◀️返回上一级##backToAutoReply");
                keywordsFormat.setReplyText("⚡️<b>规则不合法，请重新添加！</b>⚡️\n当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前可输入状态：<b>" + addRuleCacheMap.getKeywordsFlagForUser(userId) + "</b>️");
                keywordsFormat.setKeywordsButtons(keywordsButtons);
                SendMessage response = (SendMessage) sendContent.createResponseMessage(update, keywordsFormat, "html");
                int messageId = sender.execute(response).getMessageId();
                addRuleCacheMap.setSettingsMessage(update.getMessage().getFrom().getId(), messageId);
            }
        }
    }

    private void transferResponse(AbsSender sender, Object response) throws TelegramApiException {
        if (response instanceof SendMessage) {
            sender.execute((SendMessage) response);
        } else if (response instanceof SendVideo) {
            sender.execute((SendVideo) response);
        } else if (response instanceof SendPhoto) {
            sender.execute((SendPhoto) response);
        }else {
            throw new RuntimeException("类型错误");
        }
    }
}
