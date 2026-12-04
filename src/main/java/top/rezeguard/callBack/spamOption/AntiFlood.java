package top.rezeguard.callBack.spamOption;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.ManagementMenu;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;
import java.util.List;

@Component
public class AntiFlood {
    @Autowired private SendContent sendContent;
    @Autowired private GroupInfoService groupInfoService;
    @Autowired private AddRuleCacheMap addRuleCacheMap;

    public void hadleCallBack(AbsSender sender, Update update) throws TelegramApiException {
        render(sender, update, "");
    }
    public void openAntiFloodFlag(AbsSender sender, Update update) throws TelegramApiException {
        change(sender, update, "open");
    }
    public void closeAntiFloodFlag(AbsSender sender, Update update) throws TelegramApiException {
        change(sender, update, "close");
    }
    private void change(AbsSender sender, Update update, String flag) throws TelegramApiException {
        String group = addRuleCacheMap.getGroupIdForUser(update.getCallbackQuery().getFrom().getId().toString());
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(group);
        if ("open".equals(flag) && !validSetting(current.getAntifloodsetting())) {
            render(sender, update, "配置无效，未开启。请联系维护者修复原有阈值。");
            return;
        }
        String feedback = "设置未改变。";
        if (!flag.equals(current.getAntifloodflag())) {
            GroupInfoWithBLOBs change = new GroupInfoWithBLOBs();
            change.setAntifloodflag(flag);
            feedback = groupInfoService.updateSelectiveByChatId(change, group) ? "设置已保存。" : "保存失败，请重试。";
        }
        render(sender, update, feedback);
    }
    public static boolean validSetting(String setting) {
        if (setting == null) return false;
        String[] values = setting.split(",", -1);
        return values.length == 2 && validThreshold(values[0]) && validThreshold(values[1]);
    }

    static boolean validThreshold(String value) {
        return value.matches("[2-9]|10|12|15|20");
    }

    private void render(AbsSender sender, Update update, String feedback) throws TelegramApiException {
        String user = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(user));
        KeywordsFormat page = new KeywordsFormat();
        page.setReplyText(ManagementMenu.header("防刷屏设置", addRuleCacheMap.getGroupNameForUser(user), addRuleCacheMap.getGroupIdForUser(user))
                + "状态：" + ManagementMenu.flag(current.getAntifloodflag())
                + "\n当前阈值（秒,条）：" + ManagementMenu.escape(current.getAntifloodsetting()) + "\n" + feedback);
        page.setKeywordsButtons(List.of("🟢 开启##openAntiFloodFlag%%🔴 关闭##closeAntiFloodFlag",
                "🔢 消息条数##setFloodInfoCount%%⏱️ 时间窗口##setFloodTime", "◀️ 返回群设置##backMainMenu"));
        sender.execute(sendContent.editResponseMessage(update, page, "html"));
    }
}
