package top.rezeguard.callBack.groupSetting;

import org.springframework.beans.factory.annotation.Autowired;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.handleService.HighDefenseVerification;
import top.rezeguard.handleService.AntiRaidService;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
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
public class SetGroupSettingView {

    @Autowired
    private SendContent sendContent;

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private AddRuleCacheMap addRuleCacheMap;

    @Autowired
    private HighDefenseVerification verification;

    @Autowired private AntiRaidService antiRaid;

    public void hadleCallBack(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("🔑进群验证设置##changeGroupCheckStatus%%🎉是/否设置进群欢迎词##changeGroupWelcomeStatus");
        keywordsButtons.add("🔍是/否进群昵称违规检测##changeIntoGroupUserNameCheckStatus%%🛡️深度防护设置##enhancedProtection");
        keywordsButtons.add("返回群设置##backMainMenu");
        keywordsFormat.setReplyText("当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前群组验证状态：<b>" + groupInfoWithBLOBs.getIntogroupcheckflag() + "</b>\n当前进群欢迎状态：<b>" + groupInfoWithBLOBs.getIntogroupwelcomeflag() + "</b>\n当前进群昵称验证状态：<b>" + groupInfoWithBLOBs.getIntogroupusernamecheckflag() + "</b>\n⚡️请选择一个操作!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    public void changeIntoGroupUserNameCheckStatus(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String intoGroupUserNameCheck = "";
        String text = "";
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getIntogroupusernamecheckflag())) {
            groupInfoWithBLOBs1.setIntogroupusernamecheckflag("open");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                intoGroupUserNameCheck = "open";
                text = "✅进群昵称检测功能已打开";
            }
        } else {
            groupInfoWithBLOBs1.setIntogroupusernamecheckflag("close");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                intoGroupUserNameCheck = "close";
                text = "❗️进群昵称检测功能已关闭";
            }
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("🔑进群验证设置##changeGroupCheckStatus%%🎉设置进群欢迎词##changeGroupWelcomeStatus");
        keywordsButtons.add("🔍进群昵称违规检测##changeIntoGroupUserNameCheckStatus%%返回群设置##backMainMenu");
        keywordsFormat.setReplyText(text + "\n当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前群组验证状态：<b>" + groupInfoWithBLOBs.getIntogroupcheckflag() + "</b>\n当前进群欢迎状态：<b>" + groupInfoWithBLOBs.getIntogroupwelcomeflag() + "</b>\n当前进群昵称验证状态：<b>" + intoGroupUserNameCheck + "</b>\n⚡️请选择一个操作!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    public void changeGroupWelcomeStatus(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String intoGroupWelcome = "";
        String text = "";
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getIntogroupwelcomeflag())) {
            groupInfoWithBLOBs1.setIntogroupwelcomeflag("open");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                intoGroupWelcome = "open";
                text = "✅进群欢迎功能已打开";
            }
        } else {
            groupInfoWithBLOBs1.setIntogroupwelcomeflag("close");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                intoGroupWelcome = "close";
                text = "❗️进群欢迎功能已关闭";
            }
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("🔑进群验证设置##changeGroupCheckStatus%%🎉设置进群欢迎词##changeGroupWelcomeStatus");
        keywordsButtons.add("🔍进群昵称违规检测##changeIntoGroupUserNameCheckStatus%%返回群设置##backMainMenu");
        keywordsFormat.setReplyText(text + "\n当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前群组验证状态：<b>" + groupInfoWithBLOBs.getIntogroupcheckflag() + "</b>\n当前进群欢迎状态：<b>" + intoGroupWelcome + "</b>\n当前进群昵称验证状态：<b>" + groupInfoWithBLOBs.getIntogroupusernamecheckflag() + "</b>\n⚡️请选择一个操作!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    public void changeGroupCheckStatus(AbsSender sender, Update update) throws TelegramApiException {
        showVerificationSettings(sender, update, "");
    }

    private void showVerificationSettings(AbsSender sender, Update update, String feedback) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        String groupId = addRuleCacheMap.getGroupIdForUser(userId);
        GroupInfoWithBLOBs settings = groupInfoService.selAllByGroupId(groupId);
        boolean enabled = "open".equals(settings.getIntogroupcheckflag());
        String mode = settings.getCaptchamode();
        String selected = HighDefenseVerification.MODE.equals(mode) ? "高防 · 私聊键盘"
                : "emoji".equals(mode) ? "渐进 · 表情验证"
                : "joinChannel".equals(mode) ? "关注关联频道" : "算术验证";
        String groupName = addRuleCacheMap.getGroupNameForUser(userId);
        KeywordsFormat page = new KeywordsFormat();
        page.setReplyText("<b>入群验证 · " + HtmlUtils.htmlEscape(groupName == null ? groupId : groupName) + "</b>"
                + "\n状态：" + (enabled ? "已开启" : "已关闭") + "\n当前方式：" + selected
                + (HighDefenseVerification.MODE.equals(mode) ? "\n" + verification.status(Long.parseLong(groupId)) : "")
                + "\n\n高防：新人先完成私聊验证，再在群里发言。"
                + "\n渐进：允许新人先入群，验证前发言会触发拦截。"
                + "\n关注关联频道需要先给 Bot 频道管理员权限。"
                + (feedback.isEmpty() ? "" : "\n\n" + feedback));
        page.setKeywordsButtons(List.of(
                "高防 · 私聊键盘##changeToHighDefense%%渐进 · 表情验证##changeToEmoji",
                "算术验证##changeToCompute%%关注关联频道##changeToJoinChannel",
                "试用高防键盘$$https://t.me/" + BaseInfo.getBotName() + "?start=_previewVerify" + groupId,
                (enabled ? "关闭验证" : "开启验证") + "##changeGroupCheckFlag%%返回##groupSetting"));
        sender.execute(sendContent.editResponseMessage(update, page, "html"));
    }

    public void changeGroupCheckFlag(AbsSender sender, Update update) throws TelegramApiException {
        String groupId = verificationGroup(update);
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(groupId);
        boolean disable = "open".equals(current.getIntogroupcheckflag());
        if (!disable && HighDefenseVerification.MODE.equals(current.getCaptchamode())
                && !checkHighDefensePermissions(sender, update, groupId)) return;

        GroupInfoWithBLOBs settings = new GroupInfoWithBLOBs();
        settings.setIntogroupcheckflag(disable ? "close" : "open");
        saveVerificationSettings(sender, update, groupId, current, settings);
    }

    public void changeToCompute(AbsSender sender, Update update) throws TelegramApiException {
        selectVerificationMode(sender, update, "compute");
    }

    public void changeToJoinChannel(AbsSender sender, Update update) throws TelegramApiException {
        selectVerificationMode(sender, update, "joinChannel");
    }

    public void changeToEmoji(AbsSender sender, Update update) throws TelegramApiException {
        selectVerificationMode(sender, update, "emoji");
    }

    public void changeToHighDefense(AbsSender sender, Update update) throws TelegramApiException {
        selectVerificationMode(sender, update, HighDefenseVerification.MODE);
    }

    private void selectVerificationMode(AbsSender sender, Update update, String mode) throws TelegramApiException {
        String groupId = verificationGroup(update);
        GroupInfoWithBLOBs current = groupInfoService.selAllByGroupId(groupId);
        GroupInfoWithBLOBs settings = new GroupInfoWithBLOBs();
        settings.setCaptchamode(mode);
        if (HighDefenseVerification.MODE.equals(mode)) {
            if (!checkHighDefensePermissions(sender, update, groupId)) return;
            settings.setIntogroupcheckflag("open");
        }
        saveVerificationSettings(sender, update, groupId, current, settings);
    }

    private String verificationGroup(Update update) {
        return addRuleCacheMap.getGroupIdForUser(update.getCallbackQuery().getFrom().getId().toString());
    }

    private void saveVerificationSettings(AbsSender sender, Update update, String groupId,
                                          GroupInfoWithBLOBs current, GroupInfoWithBLOBs settings) throws TelegramApiException {
        if (!groupInfoService.updateSelectiveByChatId(settings, groupId)) {
            showVerificationSettings(sender, update, "保存失败，请重试。");
            return;
        }
        boolean stopped = HighDefenseVerification.enabled(current)
                && ("close".equals(settings.getIntogroupcheckflag()) || (settings.getCaptchamode() != null
                && !HighDefenseVerification.MODE.equals(settings.getCaptchamode())));
        if (stopped) verification.cancelGroup(Long.parseLong(groupId));
        showVerificationSettings(sender, update, stopped ? "设置已保存，正在清理原有高防验证限制。" : "设置已保存。");
    }

    private boolean checkHighDefensePermissions(AbsSender sender, Update update, String groupId) throws TelegramApiException {
        if (!sender.execute(GetChat.builder().chatId(groupId).build()).isSuperGroupChat()) {
            sender.execute(sendContent.messageText(update, "高防验证只在超级群组可用。"));
            return false;
        }
        ChatMember bot = sender.execute(GetChatMember.builder().chatId(groupId).userId(BaseInfo.getBotId()).build());
        ChatMemberAdministrator admin = bot instanceof ChatMemberAdministrator ? (ChatMemberAdministrator) bot : null;
        boolean needsDelete = admin == null || !Boolean.TRUE.equals(admin.getCanDeleteMessages());
        boolean needsRestrict = admin == null || !Boolean.TRUE.equals(admin.getCanRestrictMembers());
        if (needsDelete || needsRestrict) {
            sender.execute(sendContent.permissionSetup(update, "选择目标群并授予删除消息和限制成员权限，然后回来开启高防。",
                    needsDelete, needsRestrict));
            return false;
        }
        return true;
    }

    /**
     * 深度防护设置子菜单(Anti-Raid / 跨群联动封禁 / CAS 公库检查)。
     */
    public void enhancedProtection(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("🚨Anti-Raid防轰炸##changeAntiRaidFlag%%🔗跨群联动封禁##changeGlobalBanFlag");
        keywordsButtons.add("🧨CAS公库检查##changeCasCheckFlag%%返回##groupSetting");
        keywordsFormat.setReplyText("当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n" +
                "Anti-Raid防轰炸状态：<b>" + groupInfoWithBLOBs.getAntiraidflag() + "</b>(参数:" + groupInfoWithBLOBs.getAntiraidsetting() + ")\n" +
                "跨群联动封禁状态：<b>" + groupInfoWithBLOBs.getGlobalbanflag() + "</b>\n" +
                "CAS公库检查状态：<b>" + groupInfoWithBLOBs.getCascheckflag() + "</b>\n" +
                "⚡️Anti-Raid:短时间大量进群时生成临时审批链接并限制新成员;联动封禁:本群永禁写入全库且入群前置检查;CAS:入群时查询公共广告号名单!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    public void changeAntiRaidFlag(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String text;
        GroupInfoWithBLOBs toUpdate = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getAntiraidflag())) {
            toUpdate.setAntiraidflag("open");
            text = groupInfoService.updateSelectiveByChatId(toUpdate, addRuleCacheMap.getGroupIdForUser(userId)) ? "✅Anti-Raid防轰炸已打开" : "❌操作失败";
        } else {
            toUpdate.setAntiraidflag("close");
            String groupId = addRuleCacheMap.getGroupIdForUser(userId);
            if (groupInfoService.updateSelectiveByChatId(toUpdate, groupId)) {
                long group = Long.parseLong(groupId);
                antiRaid.stop(group, Long.parseLong(userId), antiRaid.currentEnd(group));
                text = "Anti-Raid 已关闭，已记录的临时限制进入恢复流程。";
            } else {
                text = "关闭失败，请重试。";
            }
        }
        sender.execute(sendContent.editResponseMessage(update, buildProtectionView(addRuleCacheMap.getGroupIdForUser(userId), text), "html"));
    }

    public void changeGlobalBanFlag(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String text;
        GroupInfoWithBLOBs toUpdate = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getGlobalbanflag())) {
            toUpdate.setGlobalbanflag("open");
            text = groupInfoService.updateSelectiveByChatId(toUpdate, addRuleCacheMap.getGroupIdForUser(userId)) ? "✅跨群联动封禁已打开" : "❌操作失败";
        } else {
            toUpdate.setGlobalbanflag("close");
            text = groupInfoService.updateSelectiveByChatId(toUpdate, addRuleCacheMap.getGroupIdForUser(userId)) ? "❗️跨群联动封禁已关闭" : "❌操作失败";
        }
        sender.execute(sendContent.editResponseMessage(update, buildProtectionView(addRuleCacheMap.getGroupIdForUser(userId), text), "html"));
    }

    public void changeCasCheckFlag(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String text;
        GroupInfoWithBLOBs toUpdate = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getCascheckflag())) {
            toUpdate.setCascheckflag("open");
            text = groupInfoService.updateSelectiveByChatId(toUpdate, addRuleCacheMap.getGroupIdForUser(userId)) ? "✅CAS公库检查已打开" : "❌操作失败";
        } else {
            toUpdate.setCascheckflag("close");
            text = groupInfoService.updateSelectiveByChatId(toUpdate, addRuleCacheMap.getGroupIdForUser(userId)) ? "❗️CAS公库检查已关闭" : "❌操作失败";
        }
        sender.execute(sendContent.editResponseMessage(update, buildProtectionView(addRuleCacheMap.getGroupIdForUser(userId), text), "html"));
    }

    private KeywordsFormat buildProtectionView(String groupId, String text) {
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(groupId);
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("🚨Anti-Raid防轰炸##changeAntiRaidFlag%%🔗跨群联动封禁##changeGlobalBanFlag");
        keywordsButtons.add("🧨CAS公库检查##changeCasCheckFlag%%返回##groupSetting");
        keywordsFormat.setReplyText(text + "\n当前群组：<b>" + groupInfoWithBLOBs.getGroupname() + "</b>\n当前群组ID：<b>" + groupInfoWithBLOBs.getGroupid() + "</b>\n" +
                "Anti-Raid防轰炸状态：<b>" + groupInfoWithBLOBs.getAntiraidflag() + "</b>(参数:" + groupInfoWithBLOBs.getAntiraidsetting() + ")\n" +
                "跨群联动封禁状态：<b>" + groupInfoWithBLOBs.getGlobalbanflag() + "</b>\n" +
                "CAS公库检查状态：<b>" + groupInfoWithBLOBs.getCascheckflag() + "</b>\n" +
                "⚡️请选择一个操作!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        return keywordsFormat;
    }

}
