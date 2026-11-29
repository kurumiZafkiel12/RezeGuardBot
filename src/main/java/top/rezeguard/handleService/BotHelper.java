package top.rezeguard.handleService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.callBack.CommonCallBack;
import top.rezeguard.callBack.deleteRuleCallBack.SetDeleteView;
import top.rezeguard.callBack.groupSetting.SetGroupSettingView;
import top.rezeguard.callBack.otherGroupSetting.NightModeAndReport;
import top.rezeguard.callBack.otherGroupSetting.NightSetting;
import top.rezeguard.callBack.replyRuleCallBack.SetAutoReplyMenu;
import top.rezeguard.callBack.spamOption.AntiFlood;
import top.rezeguard.callBack.spamOption.SetFloodInfoCount;
import top.rezeguard.callBack.spamOption.SetFloodTime;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.DeleteGropuRuleMapEntity;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.scheduledTasks.HandleOption;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.*;
import top.rezeguard.utils.groupCaptch.AdminAllow;
import top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;
import top.rezeguard.utils.ruleCacheMap.DeleteRuleCacheMap;

import java.util.ArrayList;
import java.util.List;

@Service
public class BotHelper {

    @Autowired
    private NightSetting nightSetting;

    @Autowired
    private SetFloodTime setFloodTime;

    @Autowired
    private SetFloodInfoCount setFloodInfoCount;

    @Autowired
    private AntiFlood antiFlood;

    @Autowired
    private TimerDelete timerDelete;

    @Autowired
    private SetAutoReplyMenu setAutoReplyMenu;

    @Autowired
    private SetDeleteView setDeleteView;

    @Autowired
    private SendContent sendContent;

    @Autowired
    private CommonCallBack commonCallBack;

    @Autowired
    private AddRuleCacheMap addRuleCacheMap;

    @Autowired
    private DeleteRuleCacheMap deleteRuleCacheMap;

    @Autowired
    private DeleteGropuRuleMap deleteGropuRuleMap;

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private KeywordFileSender keywordFileSender;

    @Autowired
    private AdminAllow adminAllow;

    @Autowired
    private SetGroupSettingView setGroupSettingView;

    @Autowired
    private AdminList adminList;

    @Autowired
    private CaptchaManagerCacheMap captchaManagerCacheMap;

    @Autowired
    private AppealService appealService;

    @Autowired
    private AntiRaidService antiRaidService;

    @Autowired
    private EmojiCaptchaService emojiCaptchaService;

    @Autowired
    private HandleOption handleOption;

    @Autowired
    private NightModeAndReport nightModeAndReport;

    @Autowired
    private FollowChannelVerification followChannelVerificationl;

    public void sendAdminButton(AbsSender sender, Update update) {
        String url = String.format("https://t.me/%s?start=_groupId%s", BaseInfo.getBotName(), update.getMessage().getChatId().toString());
        List<String> keywordsButtons = new ArrayList<>();
        keywordsButtons.add("🤖Bot设置$$" + url);
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsFormat.setReplyText("点击跳转至群组设置：");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        timerDelete.sendTimedMessage(sender, (SendMessage) sendContent.createResponseMessage(update, keywordsFormat, "def"), 10);
    }


    public void sendInlineKeyboard(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getMessage().getFrom().getId().toString();

        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("📝规则设置##autoReply%%⚙️群组设置##groupSetting");
        keywordsButtons.add("🕐打开/关闭定时发送消息##cronOption%%🔮打开/关闭AI##aiOption");
        keywordsButtons.add("🌊防刷屏模式##antiFlood%%💎其他群组设置##otherGroupSetting");
        keywordsButtons.add("👨🏻‍💻仓库地址$$https://github.com/kurumiZafkiel12/RezeGuardBot%%👥官方群组$$https://t.me/rezeguardbot");
        keywordsButtons.add("❌关闭菜单##closeMenu");
        keywordsFormat.setReplyText("当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前可输入状态：<b>" + addRuleCacheMap.getKeywordsFlagForUser(userId) + "</b>\n当前定时发送消息状态：<b>" + addRuleCacheMap.getCrontabFlagForUser(userId) + "</b>\n当前AI状态：<b>" + addRuleCacheMap.getAiFlagForUser(userId) + "</b>\n⚡️请选择一个操作!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute((SendMessage) sendContent.createResponseMessage(update, keywordsFormat, "html"));
    }

    public void handleCallbackQuery(AbsSender sender, Update update) throws TelegramApiException {
        CallbackQuery callbackQuery = update.getCallbackQuery();
        String callbackData = callbackQuery.getData();
        if (callbackData == null || callbackData.isEmpty()) return;

        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        answer.setCallbackQueryId(callbackQuery.getId());
        switch (callbackData) {
            case "changeGroupCheckFlag":
                setGroupSettingView.changeGroupCheckFlag(sender, update);
                return;
            case "changeToJoinChannel":
                setGroupSettingView.changeToJoinChannel(sender, update);
                return;
            case "changeToEmoji":
                setGroupSettingView.changeToEmoji(sender, update);
                return;
            case "changeToCompute":
                setGroupSettingView.changeToCompute(sender, update);
                return;
            case "answerReplyhandle":
                followChannelVerificationl.answerReplyhandle(sender, update);
                return;
            case "openCanSendMediaFlag":
                nightSetting.openCanSendMediaFlag(sender, update);
                return;
            case "closeCanSendMediaFlag":
                nightSetting.closeCanSendMediaFlag(sender, update);
                return;
            case "nightSetting":
                nightSetting.hadleCallBack(sender, update);
                return;
            case "spamChannelBot":
                nightModeAndReport.spamChannelBot(sender, update);
                return;
            case "setFloodTime":
                setFloodTime.haddle(sender, update, false);
                return;
            case "setFloodInfoCount":
                setFloodInfoCount.haddle(sender, update, false);
                return;
            case "closeAntiFloodFlag":
                antiFlood.closeAntiFloodFlag(sender, update);
                return;
            case "openAntiFloodFlag":
                antiFlood.openAntiFloodFlag(sender, update);
                return;
            case "antiFlood":
                antiFlood.hadleCallBack(sender, update);
                return;
            case "changeIntoGroupUserNameCheckStatus":
                setGroupSettingView.changeIntoGroupUserNameCheckStatus(sender, update);
                return;
            case "enhancedProtection":
                setGroupSettingView.enhancedProtection(sender, update);
                return;
            case "changeAntiRaidFlag":
                setGroupSettingView.changeAntiRaidFlag(sender, update);
                return;
            case "changeGlobalBanFlag":
                setGroupSettingView.changeGlobalBanFlag(sender, update);
                return;
            case "changeCasCheckFlag":
                setGroupSettingView.changeCasCheckFlag(sender, update);
                return;
            case "changeGroupWelcomeStatus":
                setGroupSettingView.changeGroupWelcomeStatus(sender, update);
                return;
            case "autoReply":
                setAutoReplyMenu.hadleCallBack(sender, update);
                return;
            case "groupSetting":
                setGroupSettingView.hadleCallBack(sender, update);
                return;
            case "changeGroupCheckStatus":
                setGroupSettingView.changeGroupCheckStatus(sender, update);
                return;
            case "addReplyRule":
                setAutoReplyMenu.addReplyRule(sender, update);
                return;
            case "selAllReplyRules":
                keywordFileSender.sendKeywordsFile(sender, update);
                return;
            case "selAndDeleteReplyRule":
                setDeleteView.deleteRuleView(sender, update);
                return;
            case "backToAutoReply":
                setAutoReplyMenu.backToAutoReply(sender, update);
                return;
            case "deleteBackToAutoReply":
                setDeleteView.deleteBackToAutoReply(sender, update);
                return;
            case "backMainMenu":
                commonCallBack.backMainMenu(sender, update);
                return;
            case "closeMenu":
                timerDelete.deletePrivateMessageImmediately(sender, update);
                return;
            case "aiOption":
                commonCallBack.aiOption(sender, update);
                return;
            case "cronOption":
                commonCallBack.cronOption(sender, update);
                return;
            case "otherGroupSetting":
                nightModeAndReport.hadleCallBack(sender, update);
                return;
            case "changeNightModeFlag":
                nightSetting.changeNightModeFlag(sender, update);
                return;
            case "reportToAdmin":
                nightModeAndReport.reportToAdmin(sender, update);
                return;
            case "clearCommand":
                nightModeAndReport.clearCommand(sender, update);
                return;
            case "close":
                timerDelete.deletePrivateUsualMessageImmediately(sender, update);
                return;
            default:
        }

        if (callbackData.startsWith("adminUnrestrict")) {

            for (ChatMember admin : adminList.getAdmins(sender, callbackQuery.getMessage().getChatId().toString())) {
                if ("GroupAnonymousBot".equals(callbackQuery.getFrom().getUserName()) || admin.getUser().getId().equals(callbackQuery.getFrom().getId())) {
                    adminAllow.allow(sender, Long.valueOf(callbackData.substring(15)), callbackQuery.getMessage().getChatId().toString(), captchaManagerCacheMap.getMessageIdForUser(callbackData.substring(15), callbackQuery.getMessage().getChatId().toString()), answer, true);
                    return;
                }
            }
            answer.setText("❌你无权执行该操作！");
            sender.execute(answer);
            return;
        }

        if (callbackData.startsWith("adminUnBan")) {
            for (ChatMember admin : adminList.getAdmins(sender, callbackQuery.getMessage().getChatId().toString())) {
                if ("GroupAnonymousBot".equals(callbackQuery.getFrom().getUserName()) || admin.getUser().getId().equals(callbackQuery.getFrom().getId())) {
                    adminAllow.allowUnBan(sender, Long.valueOf(callbackData.substring(10)), callbackQuery.getMessage().getChatId().toString(), captchaManagerCacheMap.getMessageIdForUser(callbackData.substring(10), callbackQuery.getMessage().getChatId().toString()), answer);
                    return;
                }
            }
            answer.setText("❌你无权执行该操作！");
            sender.execute(answer);
            return;
        }

        if (callbackData.startsWith("adminUnmute")) {
            for (ChatMember admin : adminList.getAdmins(sender, callbackQuery.getMessage().getChatId().toString())) {
                if ("GroupAnonymousBot".equals(callbackQuery.getFrom().getUserName()) || admin.getUser().getId().equals(callbackQuery.getFrom().getId())) {
                    adminAllow.allow(sender, Long.valueOf(callbackData.substring(11)), callbackQuery.getMessage().getChatId().toString(), captchaManagerCacheMap.getMessageIdForUser(callbackData.substring(11), callbackQuery.getMessage().getChatId().toString()), answer, false);
                    return;
                }
            }
            answer.setText("❌你无权执行该操作！");
            sender.execute(answer);
            return;
        }

        if (callbackData.startsWith("appealReq_")) {
            appealService.handleAppealReq(sender, update, answer);
            return;
        }

        if (callbackData.startsWith("adminAppealYes_")) {
            appealService.handleAppealYes(sender, update, answer);
            return;
        }

        if (callbackData.startsWith("adminAppealNo_")) {
            appealService.handleAppealNo(sender, update, answer);
            return;
        }

        if (callbackData.startsWith("raidOff_")) {
            antiRaidService.handleRaidOff(sender, update, answer);
            return;
        }

        if (callbackData.startsWith("emojiCaptcha_")) {
            emojiCaptchaService.handleEmojiClick(sender, update, answer);
            return;
        }

        if (callbackData.startsWith("floodInfoCount")) {
            setFloodInfoCount.haddle(sender, update, true);
        }

        if (callbackData.startsWith("floodTime")) {
            setFloodTime.haddle(sender, update, true);
        }

        if (deleteGropuRuleMap.getGroupRuleMapSize() > 0) {
            String chatId = deleteRuleCacheMap.getGroupIdForUser(update.getCallbackQuery().getFrom().getId().toString());
            String longUuid = deleteGropuRuleMap.getAllRulesFromGroupId(chatId).getShortUuidToFullUuidMap().get(callbackData);
            if (longUuid != null && callbackData.equals(longUuid.substring(0, 5))) {
                DeleteGropuRuleMapEntity deleteGropuRuleMapEntity = new DeleteGropuRuleMapEntity(deleteGropuRuleMap);
                GroupInfoWithBLOBs groupInfoWithBLOBs = new GroupInfoWithBLOBs();
                groupInfoWithBLOBs.setKeywords(deleteGropuRuleMapEntity.removeRuleAndAssembleString(chatId, longUuid).trim());
                if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs, chatId)) {
                    GroupInfoWithBLOBs groupInfoWithBLOBs2 = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(update.getCallbackQuery().getFrom().getId().toString()));
                    String groupName = groupInfoWithBLOBs2.getGroupname();
                    String keyWords = groupInfoWithBLOBs2.getKeywords();
                    if (StringUtils.hasText(keyWords)) {
                        handleOption.ruleHandle(sender, addRuleCacheMap.getGroupIdForUser(update.getCallbackQuery().getFrom().getId().toString()), groupName, keyWords);
                    }
                    setDeleteView.deleteRuleSuccessCallBack(sender, update);
                }

            }
        }
    }

}
