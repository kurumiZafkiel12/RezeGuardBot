package top.rezeguard.callBack.otherGroupSetting;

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
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;

import java.util.ArrayList;
import java.util.List;

@Component
public class NightSetting {

    @Autowired
    private SendContent sendContent;

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private AddRuleCacheMap addRuleCacheMap;

    @Autowired
    private SchedulerService schedulerService;

    @Autowired
    private HandleOption handleOption;

    public void hadleCallBack(AbsSender sender, Update update) throws TelegramApiException {
        render(sender, update, "");
    }

    public void openCanSendMediaFlag(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        String groupId = addRuleCacheMap.getGroupIdForUser(userId);
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(groupId);
        String text = "✅夜间值守模式已为开启状态";
        if ("close".equals(current.getCansendmediaflag())) {
            GroupInfoWithBLOBs change = new GroupInfoWithBLOBs();
            change.setCansendmediaflag("open");
            text = groupInfoService.updateSelectiveByChatId(change, groupId) ? "✅夜间值守模式已打开" : "保存失败，请重试。";
        }
        render(sender, update, text);
    }

    public void closeCanSendMediaFlag(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        String groupId = addRuleCacheMap.getGroupIdForUser(userId);
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(groupId);
        String text = "❗️夜间值守模式已为关闭状态";
        if ("open".equals(current.getCansendmediaflag())) {
            GroupInfoWithBLOBs change = new GroupInfoWithBLOBs();
            change.setCansendmediaflag("close");
            text = groupInfoService.updateSelectiveByChatId(change, groupId) ? "❗️夜间值守模式已关闭" : "保存失败，请重试。";
        }
        render(sender, update, text);
    }

    public void changeNightModeFlag(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        String groupId = addRuleCacheMap.getGroupIdForUser(userId);
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(groupId);
        String groupName = current.getGroupname();
        String keyWords = current.getKeywords();
        String text = "保存失败，请重试。";
        GroupInfoWithBLOBs change = new GroupInfoWithBLOBs();
        if ("close".equals(current.getNightmodeflag())) {
            change.setNightmodeflag("open");
            if (groupInfoService.updateSelectiveByChatId(change, groupId)) {
                text = "✅夜间值守任务已打开";
                if (StringUtils.hasText(keyWords)) {
                    handleOption.ruleHandle(sender, groupId, groupName, keyWords);
                }
            }
        } else {
            change.setNightmodeflag("close");
            if (groupInfoService.updateSelectiveByChatId(change, groupId)) {
                text = "❗夜间值守任务已关闭";
                schedulerService.clearJobsWithGroupPrefix("AllowMediajob_" + current.getGroupid());
                schedulerService.clearJobsWithGroupPrefix("ForBidMediajob_" + current.getGroupid());
            }
        }
        render(sender, update, text);
    }

    private void render(AbsSender sender, Update update, String feedback) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        String groupId = addRuleCacheMap.getGroupIdForUser(userId);
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(groupId);
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("✳️ 临时开启夜间值守模式##openCanSendMediaFlag%%❎ 临时关闭夜间值守模式##closeCanSendMediaFlag");
        keywordsButtons.add("👑 打开/关闭夜间值守任务##changeNightModeFlag");
        keywordsButtons.add("◀️ 返回##otherGroupSetting");
        keywordsFormat.setReplyText(top.rezeguard.utils.ManagementMenu.header("夜间值守设置",
                addRuleCacheMap.getGroupNameForUser(userId), groupId)
                + "夜间值守模式：" + top.rezeguard.utils.ManagementMenu.flag(current.getCansendmediaflag())
                + "\n夜间值守任务：" + top.rezeguard.utils.ManagementMenu.flag(current.getNightmodeflag())
                + "\n⚠️夜间值守任务开关针对定时任务；如需立即生效请使用上方临时开关。"
                + (feedback.isEmpty() ? "" : "\n" + feedback));
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }


}
