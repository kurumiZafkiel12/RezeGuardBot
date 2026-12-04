package top.rezeguard.callBack.spamOption;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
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
public class SetFloodInfoCount {

    @Autowired
    private SendContent sendContent;

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private AddRuleCacheMap addRuleCacheMap;

    public void haddle(AbsSender sender, Update update, boolean mode) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        if (!AntiFlood.validSetting(groupInfoWithBLOBs.getAntifloodsetting())) {
            KeywordsFormat error = new KeywordsFormat();
            error.setReplyText(top.rezeguard.utils.ManagementMenu.header("防刷屏设置",
                    addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getGroupIdForUser(userId))
                    + "配置无效，未保存。请联系维护者修复原有阈值。");
            error.setKeywordsButtons(java.util.List.of("返回防刷屏##antiFlood"));
            sender.execute(sendContent.editResponseMessage(update, error, "html"));
            return;
        }
        String feedback = "";
        String second = "";
        String infoCount = "";
        if (!mode && StringUtils.hasText(groupInfoWithBLOBs.getAntifloodsetting())) {
            second = groupInfoWithBLOBs.getAntifloodsetting().split(",")[0];
            infoCount = groupInfoWithBLOBs.getAntifloodsetting().split(",")[1];
        }
        String data = update.getCallbackQuery().getData();
        if (mode && (!data.startsWith("floodInfoCount") || !AntiFlood.validThreshold(data.substring("floodInfoCount".length())))) {
            KeywordsFormat error = new KeywordsFormat();
            error.setReplyText(top.rezeguard.utils.ManagementMenu.header("防刷屏设置",
                    addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getGroupIdForUser(userId))
                    + "无效的数值，请使用菜单按钮重新选择。");
            error.setKeywordsButtons(java.util.List.of("返回防刷屏##antiFlood"));
            sender.execute(sendContent.editResponseMessage(update, error, "html"));
            return;
        }
        if (mode) {
            String count = update.getCallbackQuery().getData().substring(14);
            GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
            groupInfoWithBLOBs1.setAntifloodsetting(groupInfoWithBLOBs.getAntifloodsetting().split(",")[0] + "," + count);
            second = groupInfoWithBLOBs.getAntifloodsetting().split(",")[0];
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                feedback = "设置已保存。";
            } else {
                feedback = "保存失败，请重试。";
            }
        }
        groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("2##floodInfoCount2%%3##floodInfoCount3%%4##floodInfoCount4%%5##floodInfoCount5");
        keywordsButtons.add("6##floodInfoCount6%%7##floodInfoCount7%%8##floodInfoCount8%%9##floodInfoCount9");
        keywordsButtons.add("10##floodInfoCount10%%12##floodInfoCount12%%15##floodInfoCount15%%20##floodInfoCount20");
        keywordsButtons.add("返回##antiFlood");
        keywordsFormat.setReplyText(top.rezeguard.utils.ManagementMenu.header("防刷屏设置",
                addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getGroupIdForUser(userId))
                + "状态：" + top.rezeguard.utils.ManagementMenu.flag(groupInfoWithBLOBs.getAntifloodflag())
                + "\n当前阈值（秒,条）：" + top.rezeguard.utils.ManagementMenu.escape(groupInfoWithBLOBs.getAntifloodsetting())
                + "\n" + feedback);
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }
}
