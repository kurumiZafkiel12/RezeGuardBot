package top.rezeguard.handleService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import top.rezeguard.entity.GroupInfo;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.Message;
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
import top.rezeguard.entity.AuditLog;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.DeleteGropuRuleMapEntity;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.scheduledTasks.HandleOption;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.*;
import top.rezeguard.utils.aiMessageCheck.AuditStatus;
import top.rezeguard.utils.groupCaptch.AdminAllow;
import top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;
import top.rezeguard.utils.ruleCacheMap.DeleteRuleCacheMap;

import java.util.ArrayList;
import java.util.List;
import java.util.Arrays;
import java.util.Collections;

@Service
public class BotHelper {

    @Autowired
    private NightSetting nightSetting;

    @Autowired
    private AuditStatus auditStatus;

    @Autowired
    private AuditLogService auditLogs;

    @Autowired
    private HighDefenseVerification highDefenseVerification;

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
    private top.rezeguard.utils.CheckUser checkUser;

    @Autowired(required = false)
    private VerificationPreviewService verificationPreviewService;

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
    private CaptchaManagerCacheMap captchaManagerCacheMap;

    @Autowired
    private AppealService appealService;

    @Autowired private PunishmentReviewMenu punishmentReviewMenu;

    @Autowired
    private AntiRaidService antiRaidService;

    @Autowired private ModerationConsole moderationConsole;
    @Autowired private JoinRequestMenu joinRequestMenu;

    @Autowired
    private EmojiCaptchaService emojiCaptchaService;

    @Autowired
    private HandleOption handleOption;

    @Autowired
    private NightModeAndReport nightModeAndReport;

    @Autowired
    private FollowChannelVerification followChannelVerificationl;

    private static final int GROUPS_PER_PAGE = 8;

    // Home/list navigation never grants settings authority. Only a rendered list is cleaned.
    private final java.util.Map<Long, Integer> navigation = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<Long, Integer> groupLists = new java.util.concurrent.ConcurrentHashMap<>();

    public void sendPrivateHome(AbsSender sender, Update update) throws TelegramApiException {
        List<String> buttons = new ArrayList<>();
        long user = update.hasCallbackQuery() ? update.getCallbackQuery().getFrom().getId() : update.getMessage().getFrom().getId();
        List<Long> pending = highDefenseVerification.pendingGroups(user);
        for (long group : pending) {
            buttons.add("继续验证 · " + highDefenseVerification.groupName(group).replace("%", "％")
                    .replace("#", "＃").replace("$", "＄") + "$$" + HighDefenseVerification.entryUrl(group, user));
        }
        buttons.add("⚙️ 管理群组##manageGroups:0");
        if (BaseInfo.canJoinGroups()) {
            buttons.add("➕ 添加到群组并设为管理员$$" + SendContent.permissionSetupUrl(BaseInfo.getBotName(), true, true));
        }
        buttons.add("✖️ 关闭##close");
        KeywordsFormat home = new KeywordsFormat();
        home.setKeywordsButtons(buttons);
        home.setReplyText(BaseInfo.canJoinGroups()
                ? "选择要管理的群组，或把蕾塞添加到新群组。"
                : "选择要管理的群组。若要添加到新群组，请让 Bot 所有者在 @BotFather 启用加群权限。");
        if (!pending.isEmpty()) home.setReplyText("你有待完成的入群验证。请选择对应的群。");
        int id;
        if (update.hasCallbackQuery()) {
            sender.execute(sendContent.editResponseMessage(update, home, "def"));
            id = update.getCallbackQuery().getMessage().getMessageId();
        } else {
            id = sender.execute((SendMessage) sendContent.createResponseMessage(update, home, "def")).getMessageId();
        }
        navigation.put(user, id);
        groupLists.remove(user);
    }

    private ChatMember getMember(AbsSender sender, String groupId, long userId) throws TelegramApiException {
        return sender.execute(GetChatMember.builder().chatId(groupId).userId(userId).build());
    }

    static boolean canManage(ChatMember member) {
        return member instanceof ChatMemberOwner || (member instanceof ChatMemberAdministrator
                && Boolean.TRUE.equals(((ChatMemberAdministrator) member).getIsAnonymous()));
    }

    static boolean isBound(GroupInfo group, long userId) {
        return group != null && group.getOwnerandanonymousadmins() != null
                && Arrays.asList(group.getOwnerandanonymousadmins().split("\\|")).contains(Long.toString(userId));
    }

    long botId() {
        return BaseInfo.getBotId();
    }

    public void sendGroupStart(AbsSender sender, Update update, GroupInfo group) throws TelegramApiException {
        String groupId = update.getMessage().getChatId().toString();
        long userId = update.getMessage().getFrom().getId();
        ChatMember bot = getMember(sender, groupId, botId());
        boolean anonymousAdmin = update.getMessage().getSenderChat() != null
                && update.getMessage().getChatId().equals(update.getMessage().getSenderChat().getId());
        ChatMember user = null;
        if (!anonymousAdmin) {
            try {
                user = getMember(sender, groupId, userId);
            } catch (TelegramApiException e) {
                if (bot instanceof ChatMemberAdministrator) throw e;
                sender.execute(sendContent.permissionSetup(update,
                        "请有授权权限的管理员选择本群，确认后我会重新检查。", true, true));
                return;
            }
        }
        if (!anonymousAdmin && !canManage(user)) {
            sender.execute(sendContent.messageText(update, "群设置由群主或匿名管理员管理。"));
            return;
        }
        String groupTitle = update.getMessage().getChat().getTitle();
        String targetLabel = StringUtils.hasText(groupTitle) ? "「" + groupTitle + "」" : "本群";
        if (!(bot instanceof ChatMemberAdministrator)) {
            sender.execute(sendContent.permissionSetup(update,
                    "需要管理员权限才能管理消息。受 Telegram 限制，点击下方按钮后需在弹窗中选择本群" + targetLabel + "确认授权（也可直接在群资料 → 管理员中手动授权）。", true, true));
            return;
        }
        ChatMemberAdministrator admin = (ChatMemberAdministrator) bot;
        boolean needsDelete = !Boolean.TRUE.equals(admin.getCanDeleteMessages());
        boolean needsRestrict = !Boolean.TRUE.equals(admin.getCanRestrictMembers());
        if (needsDelete || needsRestrict) {
            List<String> missing = new ArrayList<>();
            if (needsDelete) missing.add("删除消息");
            if (needsRestrict) missing.add("限制成员");
            sender.execute(sendContent.permissionSetup(update,
                    "还缺少「" + String.join("」「", missing) + "」权限。点击下方按钮后请在弹窗中选择本群" + targetLabel + "确认授权（也可直接在群资料 → 管理员中开启）。",
                    needsDelete, needsRestrict));
        } else if (isBound(group, userId) || (anonymousAdmin && group != null
                && StringUtils.hasText(group.getOwnerandanonymousadmins()))) {
            sendAdminButton(sender, update);
        } else {
            GroupInfoWithBLOBs binding = new GroupInfoWithBLOBs();
            binding.setOwnerandanonymousadmins(checkUser.fetchHighAdminList(sender, update));
            binding.setGroupname(groupTitle);
            binding.setSettingtimestamp(String.valueOf(System.currentTimeMillis()));
            if (!groupInfoService.updateSelectiveByChatId(binding, groupId)) {
                binding.setGroupid(groupId);
                groupInfoService.addGroup(binding, update.getMessage().getChat().isSuperGroupChat());
            }
            sendAdminButton(sender, update);
        }
    }

    private boolean hasLiveGroupAccess(AbsSender sender, String groupId, long userId) {
        try {
            return groupId != null && canManage(getMember(sender, groupId, userId));
        } catch (TelegramApiException ignored) {
            // A group can outlive the bot's membership in the database.
            return false;
        }
    }

    public boolean canUseSettings(AbsSender sender, long userId) {
        return addRuleCacheMap.getSettingsMessage(userId) != null
                && hasLiveGroupAccess(sender, addRuleCacheMap.getGroupIdForUser(Long.toString(userId)), userId);
    }

    public void openBoundGroup(AbsSender sender, Update update, String groupId) throws TelegramApiException {
        boolean fromButton = update.hasCallbackQuery();
        long userId = fromButton ? update.getCallbackQuery().getFrom().getId() : update.getMessage().getFrom().getId();
        GroupInfoWithBLOBs group = groupInfoService.selAllByGroupId(groupId);
        if (!isBound(group, userId) || !hasLiveGroupAccess(sender, groupId, userId)) {
            String text = "无法打开该群。请让群主在群内重新发送 /setbot。";
            if (fromButton) {
                AnswerCallbackQuery answer = new AnswerCallbackQuery();
                answer.setCallbackQueryId(update.getCallbackQuery().getId());
                answer.setText(text);
                sender.execute(answer);
            } else {
                sender.execute(sendContent.messageText(update, text));
            }
            return;
        }

        // Invalidate before changing context: a failed Telegram render must not
        // authorize the previous group's message against the new group.
        Integer previous = addRuleCacheMap.getSettingsMessage(userId);
        if (previous != null) exitSettingsIfActive(userId, previous);
        Integer list = groupLists.remove(userId);
        navigation.remove(userId);
        String user = Long.toString(userId);
        String groupName = StringUtils.hasText(group.getGroupname()) ? group.getGroupname() : groupId;
        addRuleCacheMap.updateUserMapping(user, groupId, groupName,
                "notallow", "open".equals(group.getAiflag()) ? "open" : "close",
                "open".equals(group.getCrontabflag()) ? "open" : "close");
        deleteRuleCacheMap.updateUserMapping(user, groupId, groupName, "notdelete");
        // A fresh message is the context generation token. Reusing a message
        // across groups would let an already queued legacy callback target B.
        try {
            addRuleCacheMap.setSettingsMessage(userId, renderGroupSettings(sender, update, user, true));
            GroupInfoWithBLOBs refreshTs = new GroupInfoWithBLOBs();
            refreshTs.setSettingtimestamp(String.valueOf(System.currentTimeMillis()));
            groupInfoService.updateSelectiveByChatId(refreshTs, groupId);
        } catch (TelegramApiException e) {
            addRuleCacheMap.clearMappingsForUser(user);
            deleteRuleCacheMap.clearMappingsForUser(user);
            throw e;
        } finally {
            Integer active = addRuleCacheMap.getSettingsMessage(userId);
            clearOldKeyboard(sender, userId, previous, active);
            if (!java.util.Objects.equals(previous, list)) clearOldKeyboard(sender, userId, list, active);
        }
        if (fromButton) {
            AnswerCallbackQuery answer = new AnswerCallbackQuery();
            answer.setCallbackQueryId(update.getCallbackQuery().getId());
            answer.setText("已打开群设置，请使用新菜单。");
            sender.execute(answer);
        }
    }

    private void clearOldKeyboard(AbsSender sender, long user, Integer old, Integer active) {
        if (old == null || old.equals(active)) return;
        EditMessageReplyMarkup cleanup = new EditMessageReplyMarkup();
        cleanup.setChatId(Long.toString(user));
        cleanup.setMessageId(old);
        cleanup.setReplyMarkup(new InlineKeyboardMarkup(Collections.emptyList()));
        try { sender.execute(cleanup); } catch (TelegramApiException ignored) {
            // Cosmetic only: authority was already revoked.
        }
    }

    private void showBoundGroups(AbsSender sender, Update update, int page) throws TelegramApiException {
        CallbackQuery callback = update.getCallbackQuery();
        List<GroupInfo> groups = groupInfoService.listBoundGroups(callback.getFrom().getId(),
                GROUPS_PER_PAGE + 1, (long) page * GROUPS_PER_PAGE);
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        for (GroupInfo group : groups.subList(0, Math.min(groups.size(), GROUPS_PER_PAGE))) {
            String name = StringUtils.hasText(group.getGroupname()) ? group.getGroupname() : group.getGroupid();
            rows.add(Collections.singletonList(button(name, "openBoundGroup:" + group.getGroupid())));
        }
        List<InlineKeyboardButton> paging = new ArrayList<>();
        if (page > 0) paging.add(button("上一页", "manageGroups:" + (page - 1)));
        if (groups.size() > GROUPS_PER_PAGE) paging.add(button("下一页", "manageGroups:" + (page + 1)));
        if (!paging.isEmpty()) rows.add(paging);
        rows.add(Collections.singletonList(button("返回首页", "privateHome")));
        EditMessageText message = new EditMessageText();
        message.setChatId(callback.getMessage().getChatId().toString());
        message.setMessageId(callback.getMessage().getMessageId());
        message.setText(groups.isEmpty() && page == 0
                ? "还没有绑定的群组。请在目标群把 Bot 设为管理员，再由群主发送 /setbot。"
                : "选择要管理的群组。");
        message.setReplyMarkup(new InlineKeyboardMarkup(rows));
        sender.execute(message);
        long user = callback.getFrom().getId();
        navigation.put(user, message.getMessageId());
        groupLists.put(user, message.getMessageId());
    }

    private InlineKeyboardButton button(String label, String callback) {
        InlineKeyboardButton button = new InlineKeyboardButton();
        button.setText(label);
        button.setCallbackData(callback);
        return button;
    }

    public void sendAdminButton(AbsSender sender, Update update) {
        String url = String.format("https://t.me/%s?start=_groupId%s", BaseInfo.getBotName(), update.getMessage().getChatId().toString());
        List<String> keywordsButtons = new ArrayList<>();
        keywordsButtons.add("打开群设置$$" + url);
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsFormat.setReplyText("点击下方按钮，在私聊中打开群设置。此入口将在 60 秒后删除。");
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        timerDelete.sendTimedMessage(sender, (SendMessage) sendContent.createResponseMessage(update, keywordsFormat, "def"), 60);
    }


    private Integer renderGroupSettings(AbsSender sender, Update update, String userId) throws TelegramApiException {
        return renderGroupSettings(sender, update, userId, false);
    }

    private Integer renderGroupSettings(AbsSender sender, Update update, String userId, boolean fresh) throws TelegramApiException {

        List<String> keywordsButtons = new ArrayList<>();
        KeywordsFormat keywordsFormat = new KeywordsFormat();
        keywordsButtons.add("📝 规则设置##autoReply%%⚙️ 群组设置##groupSetting");
        keywordsButtons.add("🕐 打开/关闭定时发送消息##cronOption");
        keywordsButtons.add("🌊 防刷屏模式##antiFlood%%💎 其他群组设置##otherGroupSetting");
        keywordsButtons.add("🛡️ 防护概览##protectionOverview%%🧰 群管工作台##mod:desk");
        keywordsButtons.add("◀️ 返回群组列表##manageGroups:0");
        keywordsButtons.add("✖️ 关闭##closeMenu");
        keywordsFormat.setReplyText(top.rezeguard.utils.ManagementMenu.header("群设置",
                addRuleCacheMap.getGroupNameForUser(userId), addRuleCacheMap.getGroupIdForUser(userId))
                + "定时消息：" + top.rezeguard.utils.ManagementMenu.flag(addRuleCacheMap.getCrontabFlagForUser(userId)));
        keywordsFormat.setKeywordsButtons(keywordsButtons);
        if (update.hasCallbackQuery() && !fresh) {
            sender.execute(sendContent.editResponseMessage(update, keywordsFormat, "html"));
            return update.getCallbackQuery().getMessage().getMessageId();
        }
        return sender.execute((SendMessage) sendContent.createResponseMessage(update, keywordsFormat, "html")).getMessageId();
    }

    private void showAuditStatus(AbsSender sender, Update update, long userId) throws TelegramApiException {
        String groupId = addRuleCacheMap.getGroupIdForUser(Long.toString(userId));
        GroupInfo settings = groupInfoService.selAllByGroupId(groupId);
        String deletion;
        try {
            ChatMember bot = getMember(sender, groupId, BaseInfo.getBotId());
            deletion = bot instanceof ChatMemberAdministrator
                    && Boolean.TRUE.equals(((ChatMemberAdministrator) bot).getCanDeleteMessages())
                    ? "已授权" : "缺少权限";
        } catch (TelegramApiException e) {
            deletion = "查询失败";
        }
        KeywordsFormat view = new KeywordsFormat();
        view.setReplyText("审核状态\nBot 删除消息权限：" + deletion
                + "\n\n本次运行累计（本地规则与删除请求）\n" + auditStatus.describe(groupId));
        view.setKeywordsButtons(Collections.singletonList("◀️ 返回防护概览##protectionOverview"));
        sender.execute(sendContent.editResponseMessage(update, view, "def"));
    }

    private static final String ENABLE_STARTER_PROTECTION = "enableStarterProtection";

    private String enableStarterProtection(AbsSender sender, Update update, long userId) throws TelegramApiException {
        String groupId = addRuleCacheMap.getGroupIdForUser(Long.toString(userId));
        GroupInfo group = groupInfoService.selAllByGroupId(groupId);
        if (group == null) return "群设置已失效。";
        boolean supergroup;
        try {
            supergroup = sender.execute(GetChat.builder().chatId(groupId).build()).isSuperGroupChat();
        } catch (TelegramApiException e) {
            return "暂时无法核验群组，请重试。";
        }
        Long botId = BaseInfo.getBotId();
        if (botId == null || !checkUser.hasLivePermission(sender, groupId, botId,
                CheckUser.Permission.DELETE_MESSAGES)) {
            return "请先给 Reze 删除消息权限。";
        }
        if (supergroup && !checkUser.hasLivePermission(sender, groupId, botId,
                CheckUser.Permission.RESTRICT_MEMBERS)) {
            return "请先给 Reze 限制成员权限。";
        }
        GroupInfoWithBLOBs patch = new GroupInfoWithBLOBs();
        if (!"open".equals(group.getAntifloodflag())) patch.setAntifloodflag("open");
        if (!AntiFlood.validSetting(group.getAntifloodsetting())) {
            patch.setAntifloodsetting(GroupInfoService.DEFAULT_FLOOD_SETTING);
        }
        if (supergroup && !"open".equals(group.getIntogroupcheckflag())) {
            patch.setCaptchamode(HighDefenseVerification.MODE);
            patch.setIntogroupcheckflag("open");
        }
        if (patch.getAntifloodflag() == null && patch.getAntifloodsetting() == null
                && patch.getIntogroupcheckflag() == null) {
            return supergroup ? "基础防护已开启。" : "防刷屏已开启。高防验证需要超级群组。";
        }
        if (!groupInfoService.updateSelectiveByChatId(patch, groupId)) return "保存失败，请重试。";
        if (auditLogs != null) {
            auditLogs.record(groupId, Long.toString(userId), "STARTER_PROTECTION_SETTINGS",
                    supergroup ? "开启基础防护" : "开启防刷屏", null, null);
        }
        showProtectionOverview(sender, update, userId);
        return supergroup ? "基础防护已开启。" : "防刷屏已开启。高防验证需要超级群组。";
    }

    private void showProtectionOverview(AbsSender sender, Update update, long userId) throws TelegramApiException {
        String groupId = addRuleCacheMap.getGroupIdForUser(Long.toString(userId));
        GroupInfo group = groupInfoService.selAllByGroupId(groupId);
        if (group == null) return;
        String permissions;
        try {
            ChatMember bot = getMember(sender, groupId, BaseInfo.getBotId());
            ChatMemberAdministrator admin = bot instanceof ChatMemberAdministrator ? (ChatMemberAdministrator) bot : null;
            permissions = "删除消息：" + (admin != null && Boolean.TRUE.equals(admin.getCanDeleteMessages()) ? "已授权" : "缺少权限")
                    + " · 限制成员：" + (admin != null && Boolean.TRUE.equals(admin.getCanRestrictMembers()) ? "已授权" : "缺少权限");
        } catch (TelegramApiException e) {
            permissions = "Telegram 权限查询失败，请稍后重试。";
        }
        KeywordsFormat view = new KeywordsFormat();
        view.setReplyText("防护概览 · " + group.getGroupname() + "\n" + permissions
                + "\n\n入群验证：" + flag(group.getIntogroupcheckflag()) + " · 防刷屏：" + flag(group.getAntifloodflag())
                + "\nAnti-Raid：" + flag(group.getAntiraidflag()) + " · CAS 公库：" + flag(group.getCascheckflag())
                + "\n跨群封禁：" + flag(group.getGlobalbanflag()));
        List<String> buttons = new ArrayList<>();
        if (!"open".equals(group.getAntifloodflag()) || !AntiFlood.validSetting(group.getAntifloodsetting())
                || !"open".equals(group.getIntogroupcheckflag())) {
            buttons.add("一键开启基础防护##" + ENABLE_STARTER_PROTECTION);
        }
        buttons.add("📊 审核状态##auditStatus%%📜 近期处置##auditHistory");
        buttons.add("🧰 群管工作台##mod:desk%%◀️ 返回群设置##backMainMenu");
        view.setKeywordsButtons(buttons);
        sender.execute(sendContent.editResponseMessage(update, view, "def"));
    }

    private String flag(String value) {
        return "open".equals(value) ? "开启" : "关闭";
    }

    private void showAuditHistory(AbsSender sender, Update update, long userId, String filter) throws TelegramApiException {
        String groupId = addRuleCacheMap.getGroupIdForUser(Long.toString(userId));
        List<String> actions;
        String label;
        switch (filter) {
            case "auditHistoryAi":
                label = "AI 审核";
                actions = List.of("AI_TEXT_DELETE", "AI_MEDIA_DELETE", "AI_VIOLATION_LIMIT", "RULE_OBSERVED");
                break;
            case "auditHistorySpam":
                label = "反垃圾";
                actions = List.of("FLOOD_PUNISH", "RAID_JOIN_RESTRICT", "RAID_LIFTED", "RAID_TRIGGERED", "RAID_RESTORED",
                        "CAS_JOIN_BLOCK", "GLOBALBAN_JOIN_BLOCK", "RULE_DELETE", "RULE_FAILED");
                break;
            case "auditHistoryReport":
                label = "举报";
                actions = List.of("REPORT_SUBMITTED", "REPORT_DECIDED");
                break;
            case "auditHistoryAppeal":
                label = "申诉";
                actions = List.of("APPEAL_SUBMITTED", "APPEAL_APPROVED", "APPEAL_REJECTED");
                break;
            default:
                label = "全部";
                actions = List.of();
        }
        List<AuditLog> entries = auditLogs.latestByGroup(groupId, actions);
        StringBuilder text = new StringBuilder("近期处置 · ").append(label).append("（最近 10 条）");
        if (entries.isEmpty()) text.append("\n\n暂无记录。");
        for (AuditLog entry : entries) {
            text.append("\n\n").append(entry.getCreatetime()).append(" · ").append(auditActionLabel(entry.getAction()));
            if (entry.getUserid() != null) text.append("\n成员 ID ").append(entry.getUserid());
            if (entry.getMessageId() != null) text.append(" · 消息 ID ").append(entry.getMessageId());
            if (entry.getAction() != null && entry.getReason() != null
                    && List.of("RULE_OBSERVED", "RULE_DELETE", "RULE_FAILED", "MOD_DRY_RUN").contains(entry.getAction())) {
                text.append("\n").append(entry.getReason());
            }
        }
        KeywordsFormat view = new KeywordsFormat();
        view.setReplyText(text.toString());
        view.setKeywordsButtons(List.of("全部##auditHistory%%反垃圾##auditHistorySpam",
                "举报##auditHistoryReport%%申诉##auditHistoryAppeal", "返回防护概览##protectionOverview"));
        sender.execute(sendContent.editResponseMessage(update, view, "def"));
    }

    private String auditActionLabel(String action) {
        if (action == null) return "处置";
        switch (action) {
            case "AI_TEXT_DELETE": return "AI 删除违规文字";
            case "AI_MEDIA_DELETE": return "AI 删除违规媒体（历史）";
            case "AI_VIOLATION_LIMIT": return "AI 违规累计限制";
            case "FLOOD_PUNISH": return "防刷屏处置";
            case "RAID_TRIGGERED": return "启动 Anti-Raid";
            case "RAID_JOIN_RESTRICT": return "Anti-Raid 限制新成员";
            case "RAID_LIFTED": return "结束 Anti-Raid";
            case "RAID_RESTORED": return "恢复 Anti-Raid 临时限制";
            case "CAS_JOIN_BLOCK": return "CAS 拦截入群";
            case "GLOBALBAN_JOIN_BLOCK": return "跨群封禁拦截入群";
            case "REPORT_SUBMITTED": return "提交举报";
            case "REPORT_DECIDED": return "处理举报";
            case "RULE_SETTINGS": return "修改文字审核规则";
            case "RULE_DELETE": return "文字规则删除消息";
            case "RULE_FAILED": return "文字规则删除失败";
            case "RULE_OBSERVED": return "观察模式命中";
            case "MOD_DRY_RUN": return "试运行命中";
            case "MOD_DRY_RUN_SETTINGS": return "修改试运行设置";
            case "APPEAL_SUBMITTED": return "提交申诉";
            case "APPEAL_APPROVED": return "申诉通过";
            case "APPEAL_REJECTED": return "申诉驳回";
            default: return "处置";
        }
    }

    public void offerVerificationPreview(AbsSender sender, Update update) throws TelegramApiException {
        long groupId = update.getMessage().getChatId();
        long userId = update.getMessage().getFrom().getId();
        if (!canManage(getMember(sender, Long.toString(groupId), userId))) {
            sender.execute(sendContent.messageText(update, "请群主或匿名管理员使用此预览。匿名管理员请切换为个人身份发送。"));
            return;
        }
        KeywordsFormat view = new KeywordsFormat();
        view.setReplyText("高防验证预览。点按钮在私聊查看示例验证码。");
        view.setKeywordsButtons(Collections.singletonList("去私信预览$$https://t.me/" + BaseInfo.getBotName()
                + "?start=_previewVerify" + groupId));
        sender.execute((SendMessage) sendContent.createResponseMessage(update, view, "def"));
    }

    public void openVerificationPreview(AbsSender sender, Update update, String groupId) throws TelegramApiException {
        long userId = update.getMessage().getFrom().getId();
        if (!hasLiveGroupAccess(sender, groupId, userId)) {
            sender.execute(sendContent.messageText(update, "无权预览该群验证。"));
            return;
        }
        highDefenseVerification.preview(sender, userId);
    }

    private void exitSettingsIfActive(long userId, Integer messageId) {
        if (addRuleCacheMap.removeSettingsMessage(userId, messageId)) {
            String user = Long.toString(userId);
            addRuleCacheMap.clearMappingsForUser(user);
            deleteRuleCacheMap.clearMappingsForUser(user);
        }
    }

    public boolean handleModerationCommand(AbsSender sender, Update update) throws TelegramApiException {
        Message message = update.getMessage();
        if (appealService != null && appealService.command(sender, message)) return true;
        String input = message.getText().trim();
        String command = input.split("\\s+", 2)[0].toLowerCase(java.util.Locale.ROOT);
        if ("/reviewcases".equals(command)) {
            String[] parts = input.split("\\s+", 2);
            if (!message.getChat().isUserChat() || !message.getChatId().equals(message.getFrom().getId())) return false;
            if (parts.length != 2 || !parts[1].matches("-[1-9][0-9]{0,17}")) {
                sender.execute(SendMessage.builder().chatId(message.getChatId().toString())
                        .text("请在私聊发送 /reviewcases 群组ID（例如 /reviewcases -1001234567890）。").build());
            } else {
                punishmentReviewMenu.open(sender, message.getFrom().getId(), parts[1]);
            }
            return true;
        }
        if ("/joinrequests".equals(command)) {
            String[] parts = input.split("\\s+", 2);
            if (parts.length != 2 || !parts[1].matches("-[1-9][0-9]{0,17}")) {
                sender.execute(SendMessage.builder().chatId(message.getChatId().toString())
                        .text("请在私聊发送 /joinrequests 群组ID（例如 /joinrequests -1001234567890）。").build());
            } else {
                joinRequestMenu.open(sender, message.getFrom().getId(), Long.parseLong(parts[1]));
            }
            return true;
        }
        if (!List.of("/myreports", "/ruleadd", "/ruledel", "/ruletest", "/exportcfg", "/copycfg",
                "/adadd", "/addel", "/adlist").contains(command)) return false;
        long user = message.getFrom().getId();
        String group = !"/myreports".equals(command) && canUseSettings(sender, user)
                ? addRuleCacheMap.getGroupIdForUser(Long.toString(user)) : null;
        if ("/copycfg".equals(command) && group != null) {
            String[] copyParts = input.split("\\s+", 2);
            if (copyParts.length < 2 || !copyParts[1].trim().matches("-?[0-9]{5,20}")
                    || !hasLiveGroupAccess(sender, copyParts[1].trim(), user)) {
                sender.execute(SendMessage.builder().chatId(Long.toString(user))
                        .text("请填写你有管理权限的源群组 ID，例如：/copycfg -1001234567890").build());
                return true;
            }
        }
        return moderationConsole.command(sender, update, group, user, input);
    }

    public void handleCallbackQuery(AbsSender sender, Update update) throws TelegramApiException {
        CallbackQuery callbackQuery = update.getCallbackQuery();
        String callbackData = callbackQuery.getData();
        if (callbackData == null || callbackData.isEmpty()) return;
        if (callbackData.startsWith(PunishmentReviewMenu.PREFIX)) {
            punishmentReviewMenu.handle(sender, callbackQuery);
            return;
        }
        if (callbackData.startsWith(JoinRequestMenu.PREFIX)) {
            joinRequestMenu.handle(sender, callbackQuery);
            return;
        }

        if (callbackData.startsWith(HighDefenseVerification.CALLBACK)) {
            highDefenseVerification.callback(sender, callbackQuery);
            return;
        }

        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        answer.setCallbackQueryId(callbackQuery.getId());
        if (appealService != null && appealService.handleLegacy(sender, callbackQuery, answer)) return;
        long userId = callbackQuery.getFrom().getId();
        boolean privateChat = callbackQuery.getMessage() != null
                && callbackQuery.getFrom().getId().equals(callbackQuery.getMessage().getChatId());
        if (privateChat && ("privateHome".equals(callbackData) || callbackData.startsWith("manageGroups:")
                || callbackData.startsWith("openBoundGroup:") || "closeMenu".equals(callbackData))) {
            Integer id = callbackQuery.getMessage().getMessageId();
            boolean current = id.equals(addRuleCacheMap.getSettingsMessage(userId));
            boolean nav = !"closeMenu".equals(callbackData) && id.equals(navigation.get(userId));
            if (!current && !nav) {
                answer.setText("这条菜单已失效，请从 /start 重新打开群设置。");
                sender.execute(answer);
                return;
            }
        }
        if (privateChat && ("privateHome".equals(callbackData) || callbackData.matches("manageGroups:[0-9]{1,9}"))) {
            int id = callbackQuery.getMessage().getMessageId();
            exitSettingsIfActive(userId, id);
            navigation.remove(userId, id);
            groupLists.remove(userId, id);
            if ("privateHome".equals(callbackData)) {
                sendPrivateHome(sender, update);
            } else {
                showBoundGroups(sender, update, Integer.parseInt(callbackData.substring("manageGroups:".length())));
            }
            sender.execute(answer);
            return;
        }
        if (privateChat && callbackData.matches("openBoundGroup:-?[0-9]{1,19}")) {
            openBoundGroup(sender, update, callbackData.substring("openBoundGroup:".length()));
            return;
        }
        if ("close".equals(callbackData) || "closeMenu".equals(callbackData)) {
            boolean exitSettings = "closeMenu".equals(callbackData);
            if (privateChat && exitSettings) {
                exitSettingsIfActive(userId, callbackQuery.getMessage().getMessageId());
            }
            if (privateChat && !exitSettings) {
                Integer id = callbackQuery.getMessage().getMessageId();
                navigation.remove(userId, id);
                groupLists.remove(userId, id);
            }
            boolean closed = timerDelete.closePrivateMenu(sender, update);
            String confirmation = exitSettings ? "已退出群设置" : "菜单已关闭";
            answer.setText(closed ? confirmation : "这条菜单暂时无法关闭");
            sender.execute(answer);
            return;
        }
        if ("answerReplyhandle".equals(callbackData)) {
            followChannelVerificationl.answerReplyhandle(sender, update);
            return;
        }

        // Public verification/moderation buttons authorize in their own handlers.
        // Every other callback belongs to the active private settings message.
        boolean publicAction = callbackData.startsWith("emojiCaptcha_")
                || callbackData.startsWith("adminUnrestrict") || callbackData.startsWith("adminUnBan")
                || callbackData.startsWith("adminUnmute")
                || callbackData.startsWith("raidOff_");
        if (!publicAction && (!privateChat || addRuleCacheMap.getSettingsMessage(userId) == null)) {
            answer.setText("请从私聊的群设置打开此页。");
            sender.execute(answer);
            return;
        }

        if (callbackQuery.getMessage() != null
                && callbackQuery.getFrom().getId().equals(callbackQuery.getMessage().getChatId())
                && !callbackData.startsWith("emojiCaptcha_")
                && addRuleCacheMap.getGroupIdForUser(callbackQuery.getFrom().getId().toString()) == null) {
            answer.setText("群设置已过期，请在群里重新发送 /setbot");
            sender.execute(answer);
            return;
        }

        Integer activeMessage = addRuleCacheMap.getSettingsMessage(userId);
        if (privateChat && activeMessage != null && !activeMessage.equals(callbackQuery.getMessage().getMessageId())
                && !callbackData.startsWith("emojiCaptcha_")) {
            answer.setText("这条菜单已失效，请从 /start 重新打开群设置。");
            sender.execute(answer);
            return;
        }

        if (("protectionOverview".equals(callbackData) || ENABLE_STARTER_PROTECTION.equals(callbackData)
                || "auditStatus".equals(callbackData)
                || callbackData.startsWith("auditHistory") || callbackData.startsWith("mod:")) && (!privateChat || activeMessage == null)) {
            answer.setText("请从私聊的群设置打开此页。");
            sender.execute(answer);
            return;
        }

        if (privateChat && activeMessage != null && !callbackData.startsWith("emojiCaptcha_")) {
            if (!canUseSettings(sender, userId)) {
                exitSettingsIfActive(userId, callbackQuery.getMessage().getMessageId());
                answer.setText("当前账号已无权管理该群组。");
                sender.execute(answer);
                return;
            }
        }

        if (callbackData.startsWith("mod:")) {
            String group = addRuleCacheMap.getGroupIdForUser(Long.toString(userId));
            answer.setText(moderationConsole.open(sender, update, group, userId, callbackData));
            sender.execute(answer);
            return;
        }

        boolean settingsAction = true;
        switch (callbackData) {
            case "changeGroupCheckFlag":
                setGroupSettingView.changeGroupCheckFlag(sender, update);
                break;
            case "previewVerifyMenu":
                if (verificationPreviewService != null) {
                    String uid = Long.toString(userId);
                    verificationPreviewService.showPreviewMenu(sender, update,
                            addRuleCacheMap.getGroupNameForUser(uid), addRuleCacheMap.getGroupIdForUser(uid));
                }
                break;
            case "changeToJoinChannel":
                setGroupSettingView.changeToJoinChannel(sender, update);
                break;
            case "changeToHighDefense":
                setGroupSettingView.changeToHighDefense(sender, update);
                break;
            case "changeToEmoji":
                setGroupSettingView.changeToEmoji(sender, update);
                break;
            case "changeToCompute":
                setGroupSettingView.changeToCompute(sender, update);
                break;
            case "openCanSendMediaFlag":
                nightSetting.openCanSendMediaFlag(sender, update);
                break;
            case "closeCanSendMediaFlag":
                nightSetting.closeCanSendMediaFlag(sender, update);
                break;
            case "nightSetting":
                nightSetting.hadleCallBack(sender, update);
                break;
            case "spamChannelBot":
                answer.setText("频道身份封禁入口已停用。");
                sender.execute(answer);
                return;
            case "setFloodTime":
                setFloodTime.haddle(sender, update, false);
                break;
            case "setFloodInfoCount":
                setFloodInfoCount.haddle(sender, update, false);
                break;
            case "closeAntiFloodFlag":
                antiFlood.closeAntiFloodFlag(sender, update);
                break;
            case "openAntiFloodFlag":
                antiFlood.openAntiFloodFlag(sender, update);
                break;
            case "antiFlood":
                antiFlood.hadleCallBack(sender, update);
                break;
            case "changeIntoGroupUserNameCheckStatus":
                setGroupSettingView.changeIntoGroupUserNameCheckStatus(sender, update);
                break;
            case "enhancedProtection":
                setGroupSettingView.enhancedProtection(sender, update);
                break;
            case "changeAntiRaidFlag":
                setGroupSettingView.changeAntiRaidFlag(sender, update);
                break;
            case "changeGlobalBanFlag":
                setGroupSettingView.changeGlobalBanFlag(sender, update);
                break;
            case "changeCasCheckFlag":
                setGroupSettingView.changeCasCheckFlag(sender, update);
                break;
            case "changeGroupWelcomeStatus":
                setGroupSettingView.changeGroupWelcomeStatus(sender, update);
                break;
            case "autoReply":
                setAutoReplyMenu.hadleCallBack(sender, update);
                break;
            case "groupSetting":
                setGroupSettingView.hadleCallBack(sender, update);
                break;
            case "changeGroupCheckStatus":
                setGroupSettingView.changeGroupCheckStatus(sender, update);
                break;
            case "addReplyRule":
                setAutoReplyMenu.addReplyRule(sender, update);
                break;
            case "selAllReplyRules":
                keywordFileSender.sendKeywordsFile(sender, update);
                break;
            case "selAndDeleteReplyRule":
                setDeleteView.deleteRuleView(sender, update);
                break;
            case "backToAutoReply":
                deleteRuleCacheMap.updateUserMapping(Long.toString(userId), addRuleCacheMap.getGroupIdForUser(Long.toString(userId)),
                        addRuleCacheMap.getGroupNameForUser(Long.toString(userId)), "notdelete");
                setAutoReplyMenu.backToAutoReply(sender, update);
                break;
            case "deleteBackToAutoReply":
                setDeleteView.deleteBackToAutoReply(sender, update);
                break;
            case ENABLE_STARTER_PROTECTION:
                answer.setText(enableStarterProtection(sender, update, userId));
                sender.execute(answer);
                return;
            case "protectionOverview":
                showProtectionOverview(sender, update, userId);
                break;
            case "auditHistory":
            case "auditHistoryAi":
            case "auditHistorySpam":
            case "auditHistoryAppeal":
            case "auditHistoryReport":
                showAuditHistory(sender, update, userId, callbackData);
                break;
            case "auditStatus":
                showAuditStatus(sender, update, userId);
                break;
            case "backMainMenu":
                renderGroupSettings(sender, update, Long.toString(userId));
                break;
            case "cronOption":
                commonCallBack.cronOption(sender, update);
                break;
            case "otherGroupSetting":
                nightModeAndReport.hadleCallBack(sender, update);
                break;
            case "changeNightModeFlag":
                nightSetting.changeNightModeFlag(sender, update);
                break;
            case "reportToAdmin":
                nightModeAndReport.reportToAdmin(sender, update);
                break;
            case "clearCommand":
                nightModeAndReport.clearCommand(sender, update);
                break;
            default:
                settingsAction = false;
        }

        if (settingsAction) {
            sender.execute(answer);
            return;
        }

        if (callbackData.startsWith("adminUnrestrict") || callbackData.startsWith("adminUnBan")
                || callbackData.startsWith("adminUnmute")) {
            if (!(callbackQuery.getMessage() instanceof Message) || callbackQuery.getMessage().getChatId() >= 0L) {
                answer.setText("请使用原群内的管理按钮。");
                sender.execute(answer);
                return;
            }
            String chatId = callbackQuery.getMessage().getChatId().toString();
            if (!checkUser.hasLivePermission(sender, chatId, userId,
                    top.rezeguard.utils.CheckUser.Permission.RESTRICT_MEMBERS)) {
                answer.setText("当前身份没有限制成员权限。");
                sender.execute(answer);
                return;
            }
            if (callbackData.startsWith("adminUnrestrict")) {
                String targetUid = callbackData.substring(15);
                Integer trackedMsgId = captchaManagerCacheMap.getMessageIdForUser(targetUid, chatId);
                Integer originalMsgId = callbackQuery.getMessage().getMessageId();
                adminAllow.allow(sender, Long.valueOf(targetUid), chatId,
                        trackedMsgId != null ? trackedMsgId : originalMsgId, answer, true);
                if (trackedMsgId != null && !trackedMsgId.equals(originalMsgId)) {
                    timerDelete.deleteByMessageIdImmediately(sender, chatId, originalMsgId);
                }
            } else if (callbackData.startsWith("adminUnBan")) {
                String targetUid = callbackData.substring(10);
                adminAllow.allowUnBan(sender, Long.valueOf(targetUid), chatId,
                        captchaManagerCacheMap.getMessageIdForUser(targetUid, chatId), answer);
            } else {
                String targetUid = callbackData.substring(11);
                adminAllow.allow(sender, Long.valueOf(targetUid), chatId,
                        captchaManagerCacheMap.getMessageIdForUser(targetUid, chatId), answer, false);
            }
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

        if (callbackData.startsWith("previewVerifyMode:") && verificationPreviewService != null) {
            String uid = Long.toString(userId);
            verificationPreviewService.showModePreview(sender, update,
                    callbackData.substring("previewVerifyMode:".length()),
                    addRuleCacheMap.getGroupNameForUser(uid), addRuleCacheMap.getGroupIdForUser(uid));
            sender.execute(answer);
            return;
        }

        if (callbackData.startsWith("previewVerifyAns:") && verificationPreviewService != null) {
            verificationPreviewService.handlePreviewAnswer(sender, update, answer, callbackData);
            return;
        }

        if (callbackData.startsWith("floodInfoCount")) {
            setFloodInfoCount.haddle(sender, update, true);
            sender.execute(answer);
            return;
        }

        if (callbackData.startsWith("floodTime")) {
            setFloodTime.haddle(sender, update, true);
            sender.execute(answer);
            return;
        }

        if (privateChat && deleteGropuRuleMap.getGroupRuleMapSize() > 0) {
            String chatId = deleteRuleCacheMap.getGroupIdForUser(update.getCallbackQuery().getFrom().getId().toString());
            if (chatId == null || deleteGropuRuleMap.getAllRulesFromGroupId(chatId) == null) return;
            String longUuid = deleteGropuRuleMap.getAllRulesFromGroupId(chatId).getShortUuidToFullUuidMap().get(callbackData);
            if (longUuid != null && callbackData.equals(longUuid.substring(0, 5))) {
                String originalRule = deleteGropuRuleMap.getAllRulesFromGroupId(chatId).getUuidToRuleMap().get(longUuid);
                DeleteGropuRuleMapEntity deleteGropuRuleMapEntity = new DeleteGropuRuleMapEntity(deleteGropuRuleMap);
                GroupInfoWithBLOBs groupInfoWithBLOBs = new GroupInfoWithBLOBs();
                groupInfoWithBLOBs.setKeywords(deleteGropuRuleMapEntity.removeRuleAndAssembleString(chatId, longUuid).trim());
                if (groupInfoService.updateSelectiveByChatId(groupInfoWithBLOBs, chatId)) {
                    GroupInfoWithBLOBs groupInfoWithBLOBs2 = groupInfoService.selAllByGroupId(chatId);
                    String groupName = groupInfoWithBLOBs2 == null ? chatId : groupInfoWithBLOBs2.getGroupname();
                    String keyWords = groupInfoWithBLOBs2 == null ? "" : groupInfoWithBLOBs2.getKeywords();
                    handleOption.ruleHandle(sender, chatId, groupName, keyWords);
                    setDeleteView.deleteRuleSuccessCallBack(sender, update);
                } else {
                    if (originalRule != null) {
                        deleteGropuRuleMap.addRuleToGroup(chatId, longUuid, originalRule);
                    }
                    setDeleteView.deleteRuleFailureCallBack(sender, update);
                    answer.setText("删除失败，请重试。");
                }
                sender.execute(answer);
            }
        }
    }

}
