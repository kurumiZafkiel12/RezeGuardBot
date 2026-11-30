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
        render(sender, update, "");
    }

    public void reportToAdmin(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        String groupId = addRuleCacheMap.getGroupIdForUser(userId);
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(groupId);
        String text = "保存失败，请重试。";
        GroupInfoWithBLOBs change = new GroupInfoWithBLOBs();
        if ("close".equals(current.getReportflag())) {
            change.setReportflag("open");
            if (groupInfoService.updateSelectiveByChatId(change, groupId)) {
                text = "✅通知Admin模式已打开";
            }
        } else {
            change.setReportflag("close");
            if (groupInfoService.updateSelectiveByChatId(change, groupId)) {
                text = "❗通知Admin模式已关闭";
            }
        }
        render(sender, update, text);
    }

    public void clearCommand(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        String groupId = addRuleCacheMap.getGroupIdForUser(userId);
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(groupId);
        String text = "保存失败，请重试。";
        GroupInfoWithBLOBs change = new GroupInfoWithBLOBs();
        if ("close".equals(current.getClearinfoflag())) {
            change.setClearinfoflag("open");
            if (groupInfoService.updateSelectiveByChatId(change, groupId)) {
                text = "✅清理指令模式已打开";
            }
        } else {
            change.setClearinfoflag("close");
            if (groupInfoService.updateSelectiveByChatId(change, groupId)) {
                text = "❗清理指令模式已关闭";
            }
        }
        render(sender, update, text);
    }

    public void spamChannelBot(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        String groupId = addRuleCacheMap.getGroupIdForUser(userId);
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(groupId);
        String text = "保存失败，请重试。";
        GroupInfoWithBLOBs change = new GroupInfoWithBLOBs();
        if ("close".equals(current.getChannelspamflag())) {
            change.setChannelspamflag("open");
            if (groupInfoService.updateSelectiveByChatId(change, groupId)) {
                text = "✅反频道马甲模式已打开";
            }
        } else {
            change.setChannelspamflag("close");
            if (groupInfoService.updateSelectiveByChatId(change, groupId)) {
                text = "❗反频道马甲模式已关闭";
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
        keywordsButtons.add("🌙 夜间值守设置##nightSetting%%🔔 打开/关闭通知Admin##reportToAdmin");
        keywordsButtons.add("🧹 清理无用指令/通知##clearCommand%%🚫 反频道马甲模式##spamChannelBot");
        keywordsButtons.add("◀️ 返回群设置##backMainMenu");
        keywordsFormat.setReplyText(top.rezeguard.utils.ManagementMenu.header("其他群组设置",
                addRuleCacheMap.getGroupNameForUser(userId), groupId)
                + "通知 Admin：" + top.rezeguard.utils.ManagementMenu.flag(current.getReportflag())
                + "\n清理指令/通知：" + top.rezeguard.utils.ManagementMenu.flag(current.getClearinfoflag())
                + "\n反频道马甲模式：" + top.rezeguard.utils.ManagementMenu.flag(current.getChannelspamflag())
                + (feedback.isEmpty() ? "" : "\n" + feedback));
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }


}
