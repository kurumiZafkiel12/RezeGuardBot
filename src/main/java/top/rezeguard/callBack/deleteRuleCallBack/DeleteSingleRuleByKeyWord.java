package top.rezeguard.callBack.deleteRuleCallBack;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.DeleteGropuRuleMap;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.ruleCacheMap.DeleteRuleCacheMap;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;

import java.util.*;

@Component
public class DeleteSingleRuleByKeyWord {

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private SendContent sendContent;

    @Autowired
    private DeleteRuleCacheMap deleteRuleCacheMap;

    @Autowired
    private AddRuleCacheMap addRuleCacheMap;

    @Autowired
    private DeleteGropuRuleMap deleteGropuRuleMap;

    public void DeleteOption(AbsSender sender, Update update) throws TelegramApiException {
        if (update.getMessage().getText() != null && !update.getMessage().getText().trim().isEmpty()) {
            String userId = update.getMessage().getFrom().getId().toString();
            String userMessage = update.getMessage().getText().trim();
            if ("candelete".equals(deleteRuleCacheMap.getDeleteKeywordFlagMap(userId))) {
                GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(deleteRuleCacheMap.getGroupIdForUser(userId));
                String settingTimestamp = groupInfoWithBLOBs.getSettingtimestamp();
                String content = groupInfoWithBLOBs.getKeywords();
                if (settingTimestamp != null && !settingTimestamp.isEmpty()) {
                    if (System.currentTimeMillis() - Long.parseLong(settingTimestamp) > (15 * 60 * 1000)) {
                        sender.execute(sendContent.messageText(update, "本次设置超时，请去群里重新发送/setbot"));
                        deleteRuleCacheMap.updateUserMapping(userId, deleteRuleCacheMap.getGroupIdForUser(userId), deleteRuleCacheMap.getGroupNameForUser(userId), "notdelete");
                    } else {
                        if (content != null && !content.isEmpty()) {
                            List<String> keywordsButtons = new ArrayList<>();
                            KeywordsFormat keywordsFormat = new KeywordsFormat();
                            Arrays.stream(content.split("\\n{2,}"))
                                    .map(String::trim)
                                    .forEach(i -> {
                                        String[] parts = i.split(" \\| ", 2);
                                        if (parts.length == 2 && parts[0].length() >= 5) {
                                            deleteGropuRuleMap.addRuleToGroup(deleteRuleCacheMap.getGroupIdForUser(userId), parts[0], parts[1]);
                                        }
                                    });
                            keywordsFormat.setReplyText(top.rezeguard.utils.ManagementMenu.header("规则设置",
                                    addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getGroupIdForUser(userId))
                                    + "当前页面最多显示匹配到的八条规则。");
                            for (Map.Entry<String, String> entry : deleteGropuRuleMap.getAllRulesFromGroupId(deleteRuleCacheMap.getGroupIdForUser(userId)).getUuidToRuleMap().entrySet()) {
                                if (entry.getValue().split("===")[0].contains(userMessage)) {
                                    keywordsButtons.add(entry.getValue().split("===")[0] + "##" + entry.getKey().substring(0, 5));
                                }
                            }
                            keywordsButtons.add("◀️返回上一级##deleteBackToAutoReply");
                            keywordsFormat.setKeywordsButtons(keywordsButtons);
                            int messageId = sender.execute((SendMessage) sendContent.createResponseMessage(
                                    update, keywordsFormat, "html")).getMessageId();
                            addRuleCacheMap.setSettingsMessage(update.getMessage().getFrom().getId(), messageId);
                        }


                    }
                }

            }
        }
    }

}
