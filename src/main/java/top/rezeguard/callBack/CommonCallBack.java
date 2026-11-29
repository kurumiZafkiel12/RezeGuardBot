package top.rezeguard.callBack;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.scheduledTasks.HandleOption;
import top.rezeguard.scheduledTasks.SchedulerService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;
import top.rezeguard.utils.SendContent;

import java.util.ArrayList;
import java.util.List;

@Component
public class CommonCallBack {

    @Autowired
    private SendContent sendContent;

    @Autowired
    private AddRuleCacheMap addRuleCacheMap;

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private SchedulerService schedulerService;

    @Autowired
    private HandleOption handleOption;


    public void cronOption(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String groupName = groupInfoWithBLOBs.getGroupname();
        String keyWords = groupInfoWithBLOBs.getKeywords();
        String crontabFlag = groupInfoWithBLOBs.getCrontabflag();
        String text = "保存失败，请重试。";
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getCrontabflag())) {
            groupInfoWithBLOBs1.setCrontabflag("open");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                crontabFlag = "open";
                text = "✅定时发送消息已打开";
                if (StringUtils.hasText(keyWords)) {
                    handleOption.ruleHandle(sender, addRuleCacheMap.getGroupIdForUser(userId), groupName, keyWords);
                }
            }
        } else {
            groupInfoWithBLOBs1.setCrontabflag("close");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                crontabFlag = "close";
                text = "❗定时发送消息已关闭";
                schedulerService.clearJobsWithGroupPrefix("OnlySendMessagejob_" + groupInfoWithBLOBs.getGroupid());
            }
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("📝规则设置##autoReply%%⚙️群组设置##groupSetting");
        keywordsButtons.add("🕐打开/关闭定时发送消息##cronOption%%🔮打开/关闭AI##aiOption");
        keywordsButtons.add("🌊防刷屏模式##antiFlood%%💎其他群组设置##otherGroupSetting");
        keywordsButtons.add("👨🏻‍💻仓库地址$$https://github.com/kurumiZafkiel12/RezeGuardBot%%👥官方群组$$https://t.me/rezeguardbot");
        keywordsButtons.add("返回##backMainMenu");
        groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        crontabFlag = "open".equals(groupInfoWithBLOBs.getCrontabflag()) ? "open" : "close";
        keywordsFormat.setReplyText(top.rezeguard.utils.ManagementMenu.header("定时消息",
                addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getGroupIdForUser(userId))
                + "状态：" + top.rezeguard.utils.ManagementMenu.flag(crontabFlag) + "\n" + text);
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        addRuleCacheMap.updateUserMapping(userId, addRuleCacheMap.getGroupIdForUser(userId), addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getKeywordsFlagForUser(userId), addRuleCacheMap.getAiFlagForUser(userId), crontabFlag);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));

    }


    public void aiOption(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        String groupId = addRuleCacheMap.getGroupIdForUser(userId);
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(groupId);
        String text = "保存失败，请重试。";
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getAiflag())) {
            groupInfoWithBLOBs1.setAiflag("open");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, groupId)) {
                text = "✅智能AI监控已打开";
            }
        } else {
            groupInfoWithBLOBs1.setAiflag("close");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, groupId)) {
                text = "❗智能AI监控已关闭";
            }
        }
        groupInfoWithBLOBs = groupInfoService.selAllByGroupId(groupId);
        String aiFlag = "open".equals(groupInfoWithBLOBs.getAiflag()) ? "open" : "close";
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("📝规则设置##autoReply%%⚙️群组设置##groupSetting");
        keywordsButtons.add("🕐打开/关闭定时发送消息##cronOption%%🔮打开/关闭AI##aiOption");
        keywordsButtons.add("🌊防刷屏模式##antiFlood%%💎其他群组设置##otherGroupSetting");
        keywordsButtons.add("👨🏻‍💻仓库地址$$https://github.com/kurumiZafkiel12/RezeGuardBot%%👥官方群组$$https://t.me/rezeguardbot");
        keywordsButtons.add("返回##backMainMenu");
        keywordsFormat.setReplyText(top.rezeguard.utils.ManagementMenu.header("AI 审核",
                addRuleCacheMap.getGroupNameForUser(userId), groupId)
                + "状态：" + top.rezeguard.utils.ManagementMenu.flag(aiFlag) + "\n" + text);
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        addRuleCacheMap.updateUserMapping(userId, groupId, addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getKeywordsFlagForUser(userId), aiFlag, addRuleCacheMap.getCrontabFlagForUser(userId));
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

}
