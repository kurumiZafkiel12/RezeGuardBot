package top.rezeguard.callBack.otherGroupSetting;


import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;

import java.util.ArrayList;
import java.util.List;

@Component
public class NightModeAndReport {

    @Autowired
    private SendContent sendContent;

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private AddRuleCacheMap addRuleCacheMap;

    public void hadleCallBack(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("🌙夜间值守设置##nightSetting%%🔔打开/关闭通知Admin##reportToAdmin");
        keywordsButtons.add("🧹清理无用指令/通知##clearCommand%%🚫反频道马甲模式##spamChannelBot");
        keywordsButtons.add("◀️返回主菜单##backMainMenu");
        keywordsButtons.add("❌关闭菜单##closeMenu");
        keywordsFormat.setReplyText("当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前通知Admin状态：<b>" + groupInfoWithBLOBs.getReportflag() + "</b>\n当前清理指令/通知状态：<b>" + groupInfoWithBLOBs.getClearinfoflag() + "</b>\n当前反频道马甲模式状态：<b>" + groupInfoWithBLOBs.getChannelspamflag() + "</b>\n⚡️请选择一个操作!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    public void reportToAdmin(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String reportFlag = "";
        String text = "";
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getReportflag())) {
            groupInfoWithBLOBs1.setReportflag("open");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                reportFlag = "open";
                text = "✅通知Admin模式已打开";
            }
        } else {
            groupInfoWithBLOBs1.setReportflag("close");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                reportFlag = "close";
                text = "❗通知Admin模式已关闭";
            }
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("🌙夜间值守设置##nightSetting%%🔔打开/关闭通知Admin##reportToAdmin");
        keywordsButtons.add("🧹清理无用指令/通知##clearCommand%%🚫反频道马甲模式##spamChannelBot");
        keywordsButtons.add("◀️返回主菜单##backMainMenu");
        keywordsButtons.add("❌关闭菜单##closeMenu");
        keywordsFormat.setReplyText(text + "\n当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前通知Admin状态：<b>" + reportFlag + "</b>\n当前清理指令/通知状态：<b>" + groupInfoWithBLOBs.getClearinfoflag() + "</b>\n当前反频道马甲模式状态：<b>" + groupInfoWithBLOBs.getChannelspamflag() + "</b>\n⚡️请选择一个操作!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));

    }

    public void clearCommand(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String clearFlag = "";
        String text = "";
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getClearinfoflag())) {
            groupInfoWithBLOBs1.setClearinfoflag("open");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                clearFlag = "open";
                text = "✅清理指令模式已打开";
            }
        } else {
            groupInfoWithBLOBs1.setClearinfoflag("close");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                clearFlag = "close";
                text = "❗清理指令模式已关闭";
            }
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("🌙夜间值守设置##nightSetting%%🔔打开/关闭通知Admin##reportToAdmin");
        keywordsButtons.add("🧹清理无用指令/通知##clearCommand%%🚫反频道马甲模式##spamChannelBot");
        keywordsButtons.add("◀️返回主菜单##backMainMenu");
        keywordsButtons.add("❌关闭菜单##closeMenu");
        keywordsFormat.setReplyText(text + "\n当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前通知Admin状态：<b>" + groupInfoWithBLOBs.getReportflag() + "</b>\n当前清理指令/通知状态：<b>" + clearFlag + "</b>\n当前反频道马甲模式状态：<b>" + groupInfoWithBLOBs.getChannelspamflag() + "</b>\n⚡️请选择一个操作!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));

    }

    public void spamChannelBot(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String spamFlag = "";
        String text = "";
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getChannelspamflag())) {
            groupInfoWithBLOBs1.setChannelspamflag("open");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                spamFlag = "open";
                text = "✅反频道马甲模式已打开";
            }
        } else {
            groupInfoWithBLOBs1.setChannelspamflag("close");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                spamFlag = "close";
                text = "❗反频道马甲模式已关闭";
            }
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("🌙夜间值守设置##nightSetting%%🔔打开/关闭通知Admin##reportToAdmin");
        keywordsButtons.add("🧹清理无用指令/通知##clearCommand%%🚫反频道马甲模式##spamChannelBot");
        keywordsButtons.add("◀️返回主菜单##backMainMenu");
        keywordsButtons.add("❌关闭菜单##closeMenu");
        keywordsFormat.setReplyText(text + "\n当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前通知Admin状态：<b>" + groupInfoWithBLOBs.getReportflag() + "</b>\n当前清理指令/通知状态：<b>" + groupInfoWithBLOBs.getClearinfoflag() + "</b>\n当前反频道马甲模式状态：<b>" + spamFlag + "</b>\n⚡️请选择一个操作!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }


}
