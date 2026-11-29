package top.rezeguard.callBack.replyRuleCallBack;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;
import top.rezeguard.utils.SendContent;

import java.util.ArrayList;
import java.util.List;

@Component
public class SetAutoReplyMenu {

    @Autowired
    private SendContent sendContent;

    @Autowired
    private AddRuleCacheMap addRuleCacheMap;

    public void hadleCallBack(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();

        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("➕添加群组规则##addReplyRule%%📝查看所有规则##selAllReplyRules");
        keywordsButtons.add("🔍查找并删除规则##selAndDeleteReplyRule%%返回群设置##backMainMenu");
        keywordsFormat.setReplyText(top.rezeguard.utils.ManagementMenu.header("规则设置",
                addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getGroupIdForUser(userId))
                + "状态：浏览规则；请选择添加、查看或查找删除。");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    public void addReplyRule(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();

        addRuleCacheMap.updateUserMapping(userId, addRuleCacheMap.getGroupIdForUser(userId), addRuleCacheMap.getGroupNameForUser(userId), "allow", addRuleCacheMap.getAiFlagForUser(userId), addRuleCacheMap.getCrontabFlagForUser(userId));
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("🔎查看使用文档$$https://github.com/kurumiZafkiel12/RezeGuardBot");
        keywordsButtons.add("◀️返回上一级##backToAutoReply");
        keywordsFormat.setReplyText(top.rezeguard.utils.ManagementMenu.header("规则设置",
                addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getGroupIdForUser(userId))
                + "状态：等待输入规则。返回可取消。");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    public void backToAutoReply(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();

        addRuleCacheMap.updateUserMapping(userId, addRuleCacheMap.getGroupIdForUser(userId), addRuleCacheMap.getGroupNameForUser(userId), "notallow", addRuleCacheMap.getAiFlagForUser(userId), addRuleCacheMap.getCrontabFlagForUser(userId));
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("➕添加群组规则##addReplyRule%%📝查看所有规则##selAllReplyRules");
        keywordsButtons.add("🔍查找并删除规则##selAndDeleteReplyRule%%返回群设置##backMainMenu");
        keywordsFormat.setReplyText(top.rezeguard.utils.ManagementMenu.header("规则设置",
                addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getGroupIdForUser(userId))
                + "状态：浏览规则；请选择添加、查看或查找删除。");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

}