package top.rezeguard.callBack.groupSetting;

import org.springframework.beans.factory.annotation.Autowired;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.handleService.HighDefenseVerification;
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
public class SetGroupSettingView {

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
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String mode = "计算型";
        if ("joinChannel".equals(groupInfoWithBLOBs.getCaptchamode())) {
            mode = "关注频道型";
        } else if ("emoji".equals(groupInfoWithBLOBs.getCaptchamode())) {
            mode = "emoji点击验证(渐进式)";
        } else if (HighDefenseVerification.MODE.equals(groupInfoWithBLOBs.getCaptchamode())) {
            mode = "高防图片验证";
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("📱切换计算型验证##changeToCompute%%💡切换至加入频道验证##changeToJoinChannel%%🧩切换emoji点击验证##changeToEmoji");
        keywordsButtons.add("高防图片验证##changeToHighDefense");
        keywordsButtons.add("🎈进群验证总开关##changeGroupCheckFlag%%◀️返回上一页##groupSetting");
        keywordsFormat.setReplyText("当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前群组验证状态：<b>" + groupInfoWithBLOBs.getIntogroupcheckflag() + "</b>\n当前进群验证模式：<b>" + mode + "</b>\n⚡️注意，在切换至关联频道验证之前，必须将Bot拉入群组关联频道，并赋予管理员权限!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    public void changeGroupCheckFlag(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        String mode = "计算型";
        if ("joinChannel".equals(groupInfoWithBLOBs.getCaptchamode())) {
            mode = "关注频道型";
        } else if ("emoji".equals(groupInfoWithBLOBs.getCaptchamode())) {
            mode = "emoji点击验证(渐进式)";
        } else if (HighDefenseVerification.MODE.equals(groupInfoWithBLOBs.getCaptchamode())) {
            mode = "高防图片验证";
        }
        String intoGroupCheckFlag = "";
        String text = "";
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        if ("close".equals(groupInfoWithBLOBs.getIntogroupcheckflag())) {
            groupInfoWithBLOBs1.setIntogroupcheckflag("open");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                intoGroupCheckFlag = "open";
                text = "✅进群验证功能已打开";
            }
        } else {
            groupInfoWithBLOBs1.setIntogroupcheckflag("close");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                intoGroupCheckFlag = "close";
                text = "❗️进群验证功能已关闭";
            }
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("📱切换计算型验证##changeToCompute%%💡切换至加入频道验证##changeToJoinChannel%%🧩切换emoji点击验证##changeToEmoji");
        keywordsButtons.add("高防图片验证##changeToHighDefense");
        keywordsButtons.add("🎈进群验证总开关##changeGroupCheckFlag%%◀️返回上一页##groupSetting");
        keywordsFormat.setReplyText(text + "\n当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前群组验证状态：<b>" + intoGroupCheckFlag + "</b>\n当前进群验证模式：<b>" + mode + "</b>\n⚡️注意，在切换至关联频道验证之前，必须将Bot拉入群组关联频道，并赋予管理员权限!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    public void changeToCompute(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        String text = "";
        String mode = "未知状态";
        String computeFlag = groupInfoWithBLOBs.getCaptchamode();
        if ("joinChannel".equals(computeFlag)) {
            groupInfoWithBLOBs1.setCaptchamode("compute");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                text += "✅已切换至计算型验证\n";
                mode = "计算型";
            }
        } else {
            text += "✅当前模式就是计算型验证\n";
            mode = "计算型";
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("📱切换计算型验证##changeToCompute%%💡切换至加入频道验证##changeToJoinChannel%%🧩切换emoji点击验证##changeToEmoji");
        keywordsButtons.add("高防图片验证##changeToHighDefense");
        keywordsButtons.add("🎈进群验证总开关##changeGroupCheckFlag%%◀️返回上一页##groupSetting");
        keywordsFormat.setReplyText(text + "\n当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前群组验证状态：<b>" + groupInfoWithBLOBs.getIntogroupcheckflag() + "</b>\n当前进群验证模式：<b>" + mode + "</b>\n⚡️注意，在切换至关联频道验证之前，必须将Bot拉入群组关联频道，并赋予管理员权限!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    public void changeToJoinChannel(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        String text = "";
        String mode = "未知状态";
        String computeFlag = groupInfoWithBLOBs.getCaptchamode();
        if ("compute".equals(computeFlag)) {
            groupInfoWithBLOBs1.setCaptchamode("joinChannel");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                text += "✅已切换至关注频道型验证\n";
                mode = "关注频道型";
            }
        } else {
            text += "✅当前模式就是关注频道型验证\n";
            mode = "关注频道型";
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("📱切换计算型验证##changeToCompute%%💡切换至加入频道验证##changeToJoinChannel%%🧩切换emoji点击验证##changeToEmoji");
        keywordsButtons.add("高防图片验证##changeToHighDefense");
        keywordsButtons.add("🎈进群验证总开关##changeGroupCheckFlag%%◀️返回上一页##groupSetting");
        keywordsFormat.setReplyText(text + "\n当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前群组验证状态：<b>" + groupInfoWithBLOBs.getIntogroupcheckflag() + "</b>\n当前进群验证模式：<b>" + mode + "</b>\n⚡️注意，在切换至关联频道验证之前，必须将Bot拉入群组关联频道，并赋予管理员权限!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
    }

    /**
     * 切换至 emoji 点击验证(渐进式)。
     */
    public void changeToHighDefense(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        String groupId = addRuleCacheMap.getGroupIdForUser(userId);
        if (!sender.execute(GetChat.builder().chatId(groupId).build()).isSuperGroupChat()) {
            sender.execute(sendContent.messageText(update, "高防验证需要超级群组，普通群组无法执行成员禁言。"));
            return;
        }
        ChatMember bot = sender.execute(GetChatMember.builder().chatId(groupId).userId(BaseInfo.getBotId()).build());
        ChatMemberAdministrator admin = bot instanceof ChatMemberAdministrator ? (ChatMemberAdministrator) bot : null;
        boolean needsDelete = admin == null || !Boolean.TRUE.equals(admin.getCanDeleteMessages());
        boolean needsRestrict = admin == null || !Boolean.TRUE.equals(admin.getCanRestrictMembers());
        if (needsDelete || needsRestrict) {
            sender.execute(sendContent.permissionSetup(update, "请选择要开启高防的群组并确认授权，然后再开启高防。",
                    needsDelete, needsRestrict));
            return;
        }
        GroupInfoWithBLOBs settings = new GroupInfoWithBLOBs();
        settings.setIntogroupcheckflag("open");
        settings.setCaptchamode(HighDefenseVerification.MODE);
        groupInfoService.updateSelectiveByChatId(settings, groupId);
        changeGroupCheckStatus(sender, update);
    }

    public void changeToEmoji(AbsSender sender, Update update) throws TelegramApiException {
        String userId = update.getCallbackQuery().getFrom().getId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(addRuleCacheMap.getGroupIdForUser(userId));
        GroupInfoWithBLOBs groupInfoWithBLOBs1 = new GroupInfoWithBLOBs();
        String text;
        String mode;
        if ("emoji".equals(groupInfoWithBLOBs.getCaptchamode())) {
            text = "✅当前模式就是emoji点击验证\n";
            mode = "emoji点击验证";
        } else {
            groupInfoWithBLOBs1.setCaptchamode("emoji");
            if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs1, addRuleCacheMap.getGroupIdForUser(userId))) {
                text = "✅已切换至emoji点击验证(渐进式:入群不立即禁言,验证前发言会被删除并升级禁言)\n";
                mode = "emoji点击验证";
            } else {
                text = "❌切换失败\n";
                mode = groupInfoWithBLOBs.getCaptchamode();
            }
        }
        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("📱切换计算型验证##changeToCompute%%💡切换至加入频道验证##changeToJoinChannel%%🧩切换emoji点击验证##changeToEmoji");
        keywordsButtons.add("高防图片验证##changeToHighDefense");
        keywordsButtons.add("🎈进群验证总开关##changeGroupCheckFlag%%◀️返回上一页##groupSetting");
        keywordsFormat.setReplyText(text + "当前群组：<b>" + addRuleCacheMap.getGroupNameForUser(userId) + "</b>\n当前群组ID：<b>" + addRuleCacheMap.getGroupIdForUser(userId) + "</b>\n当前群组验证状态：<b>" + groupInfoWithBLOBs.getIntogroupcheckflag() + "</b>\n当前进群验证模式：<b>" + mode + "</b>\n⚡️注意，在切换至关联频道验证之前，必须将Bot拉入群组关联频道，并赋予管理员权限!⚡️");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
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
                "⚡️Anti-Raid:短时间大量进群自动切换审批制并限制新成员;联动封禁:本群永禁写入全库且入群前置检查;CAS:入群时查询公共广告号名单!⚡️");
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
            text = groupInfoService.updateSelectiveByChatId(toUpdate, addRuleCacheMap.getGroupIdForUser(userId)) ? "❗️Anti-Raid防轰炸已关闭" : "❌操作失败";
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
