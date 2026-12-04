package top.rezeguard.handleService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.GlobalBan;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GlobalBanService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.ManagementMenu;
import top.rezeguard.utils.AdminList;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.BanOrUnBan;
import top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.util.*;
import java.util.regex.Pattern;

@Service
public class NewMemberIntoGroup {

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private BotRecordService botRecordService;

    @Autowired
    private RestrictOrUnrestrictUser restrictOrUnrestrictUser;

    @Autowired
    private SendContent sendContent;

    @Autowired
    private TimerDelete timerDelete;

    @Autowired
    private CaptchaManagerCacheMap captchaManagerCacheMap;

    @Autowired private GroupResources community;

    @Autowired
    private GlobalBanService globalBanService;

    @Autowired
    private BanOrUnBan banOrUnBan;

    @Autowired
    private AuditLogService auditLogService;

    @Autowired
    private AdminList adminList;


    @Autowired
    private HighDefenseVerification highDefenseVerification;

    @Autowired private AntiRaidService antiRaidService;
    @Autowired private ModerationDryRun dryRun;
    @Autowired private CheckUser checkUser;

    public void handleMessage(AbsSender sender, Update update, User outUser) throws TelegramApiException {


        Long userId;
        String firstName;
        String lastName;
        Long chatId;
        String groupTitle;
        String joinedTime;
        if (outUser == null) {
            ChatMember member = update.getChatMember().getNewChatMember();
            userId = member.getUser().getId();
            firstName = member.getUser().getFirstName();
            lastName = member.getUser().getLastName();
            chatId = update.getChatMember().getChat().getId();
            groupTitle = update.getChatMember().getChat().getTitle();
            joinedTime = update.getChatMember().getDate().toString();
        } else {
            userId = outUser.getId();
            firstName = outUser.getFirstName();
            lastName = outUser.getLastName();
            chatId = update.getMessage().getChat().getId();
            groupTitle = update.getMessage().getChat().getTitle();
            joinedTime = update.getMessage().getDate().toString();
        }

        if (lastName == null) {
            lastName = "";
        }

        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(chatId.toString());

        // 跨群联动封禁 + CAS 公共反垃圾名单前置检查(bot 与管理员不拦)
        boolean joinerIsBot = Boolean.TRUE.equals(outUser != null ? outUser.getIsBot()
                : update.getChatMember().getNewChatMember().getUser().getIsBot());
        boolean isAdminJoin = false;
        try {
            for (ChatMember adminMember : adminList.getAdmins(sender, chatId.toString())) {
                if (adminMember.getUser().getId().equals(userId)) {
                    isAdminJoin = true;
                    break;
                }
            }
        } catch (Exception ignored) {
        }
        if (groupInfoWithBLOBs != null && !joinerIsBot && !isAdminJoin) {
            GlobalBan globalBan = "open".equals(groupInfoWithBLOBs.getGlobalbanflag())
                    ? globalBanService.getGlobalBan(userId.toString()) : null;
            if (globalBan != null) {
                if ((dryRun == null || !dryRun.preview(chatId.toString(), userId, null, "跨群联动封禁名单", "永久封禁"))
                        && banOrUnBan.banUserById(sender, userId, chatId.toString(), 0L)) {
                    auditLogService.record(chatId.toString(), userId.toString(), "GLOBALBAN_JOIN_BLOCK",
                            "命中联动封禁:" + globalBan.getReason() + "(来源群:" + globalBan.getSourcegroupid() + ")", null, null);
                    String banText = String.format("🚫 用户 <b><a href=\"tg://user?id=%d\">%s</a></b> 命中跨群联动封禁名单，已自动封禁！", userId, firstName);
                    SendMessage banNotice = new SendMessage();
                    banNotice.setChatId(chatId.toString());
                    banNotice.setText(banText);
                    banNotice.setParseMode(ParseMode.HTML);
                    timerDelete.sendTimedMessage(sender, banNotice, 60);
                    return;
                }
            } else if ("open".equals(groupInfoWithBLOBs.getCascheckflag()) && globalBanService.isCasBanned(userId.toString())
                    && (dryRun == null || !dryRun.preview(chatId.toString(), userId, null, "CAS 公共反垃圾名单", "永久封禁"))
                    && banOrUnBan.banUserById(sender, userId, chatId.toString(), 0L)) {
                auditLogService.record(chatId.toString(), userId.toString(), "CAS_JOIN_BLOCK", "命中CAS公共反垃圾名单,已自动封禁", null, null);
                String casText = String.format("🚫 用户 <b><a href=\"tg://user?id=%d\">%s</a></b> 命中 CAS 公共反垃圾名单，已自动封禁！", userId, firstName);
                SendMessage casNotice = new SendMessage();
                casNotice.setChatId(chatId.toString());
                casNotice.setText(casText);
                casNotice.setParseMode(ParseMode.HTML);
                timerDelete.sendTimedMessage(sender, casNotice, 60);
                return;
            }
        }

        User member = outUser == null ? update.getChatMember().getNewChatMember().getUser() : outUser;
        boolean supergroup = outUser == null ? update.getChatMember().getChat().isSuperGroupChat()
                : update.getMessage().getChat().isSuperGroupChat();
        if (supergroup && !joinerIsBot && !isAdminJoin && groupInfoWithBLOBs != null
                && "open".equals(groupInfoWithBLOBs.getAntiraidflag()) && antiRaidService.isRaidActive(chatId.toString())) {
            if (intoGroupNameCheck(sender, userId, chatId, groupInfoWithBLOBs, firstName, lastName)
                    || antiRaidService.handleJoinDuringRaid(sender, chatId, member, Long.parseLong(joinedTime))) return;
        }

        if (supergroup && HighDefenseVerification.enabled(groupInfoWithBLOBs)) {
            if (!joinerIsBot && !isAdminJoin && !intoGroupNameCheck(
                    sender, userId, chatId, groupInfoWithBLOBs, firstName, lastName)) {
                Long bot = BaseInfo.getBotId();
                if (bot != null && checkUser.hasLivePermission(sender, chatId.toString(), bot,
                        CheckUser.Permission.RESTRICT_MEMBERS, CheckUser.Permission.DELETE_MESSAGES)) {
                    highDefenseVerification.joined(sender, chatId, userId, Long.parseLong(joinedTime));
                } else {
                    botRecordService.addUserRecord(chatId.toString(), userId.toString(), joinedTime);
                }
                if (community != null && outUser == null) community.customWelcome(sender, chatId, firstName, groupTitle);
            } else if (joinerIsBot || isAdminJoin) {
                botRecordService.addUserRecord(chatId.toString(), userId.toString(), joinedTime);
            }
            return;
        }

        if (intoGroupNameCheck(sender, userId, chatId, groupInfoWithBLOBs, firstName, lastName)) {
            return;
        }

        if (groupInfoWithBLOBs != null && "close".equals(groupInfoWithBLOBs.getIntogroupcheckflag())) {
            botRecordService.addUserRecord(chatId.toString(), userId.toString(), joinedTime);
            if (community != null && !joinerIsBot && !community.customWelcome(sender, chatId, firstName, groupTitle)
                    && "open".equals(groupInfoWithBLOBs.getIntogroupwelcomeflag())) {
                sendLegacyWelcome(sender, chatId, userId, firstName, groupInfoWithBLOBs);
            }
        }

        if (groupInfoWithBLOBs != null && "open".equals(groupInfoWithBLOBs.getIntogroupcheckflag())) {
            if (joinerIsBot || isAdminJoin) {
                botRecordService.addUserRecord(chatId.toString(), userId.toString(), joinedTime);
                return;
            }
            if (community != null && outUser == null) community.customWelcome(sender, chatId, firstName, groupTitle);
            synchronized (captchaManagerCacheMap.lock(userId.toString(), chatId.toString())) {
                if (captchaManagerCacheMap.getMessageIdForUser(userId.toString(), chatId.toString()) != null) {
                    return;
                }
                String url = String.format("https://t.me/%s?start=_intoGroupInfo%sand%s", BaseInfo.getBotName(), chatId.toString(), userId.toString());
                // emoji 模式启用渐进式验证——入群不立即禁言,未验证发言会被删除并升级禁言,超时才禁言
                boolean progressiveCaptcha = "emoji".equals(groupInfoWithBLOBs.getCaptchamode());
                if (!progressiveCaptcha) {
                    restrictOrUnrestrictUser.restrictUser(sender, userId, chatId.toString(), 0L);
                }
                KeywordsFormat keywordsFormat = new KeywordsFormat();
                List<String> keywordsButtons = new ArrayList<>();
                keywordsButtons.add("👥管理员解禁##adminUnrestrict" + userId);
                keywordsButtons.add("❗️点击验证$$" + url);
                keywordsFormat.setKeywordsButtons(keywordsButtons);
                String text;
                if (progressiveCaptcha) {
                    text = String.format("欢迎 <b><a href=\"tg://user?id=%d\">%s</a></b> 加入<b> %s </b>, 现在你需要在<b>90秒内</b>点击下面的验证按钮完成验证!验证前发言会被删除,超时将永久限制发言！", userId, firstName, groupTitle);
                } else {
                    text = String.format("欢迎 <b><a href=\"tg://user?id=%d\">%s</a></b> 加入<b> %s </b>, 现在你需要在<b>90秒内</b>点击下面的验证按钮完成验证，超时将永久限制发言！", userId, firstName, groupTitle);
                }
                keywordsFormat.setReplyText(text);
                Message message1 = sender.execute((SendMessage) sendContent.createResponseMessage(update, keywordsFormat, "html"));
                Integer messageId = message1.getMessageId();
                captchaManagerCacheMap.updateUserMapping(userId.toString(), chatId.toString(), 0, messageId);
                String text1 = String.format("用户 <b><a href=\"tg://user?id=%d\">%s</a></b> 在 <b>90秒内</b> 未进行验证，永久限制发言！", userId, firstName);
                SendMessage notification = new SendMessage();
                notification.setChatId(chatId);
                notification.setText(text1);
                notification.setParseMode(ParseMode.HTML);
                if (progressiveCaptcha) {
                    timerDelete.deleteMessageNotifyAndRestrictAfterDelay(sender, notification, chatId.toString(), messageId, 90, userId, 20);
                } else {
                    timerDelete.deleteMessageAndNotifyAfterDelay(sender, notification, chatId.toString(), messageId, 90, userId, 20);
                }
            }
        }
    }

    private void sendLegacyWelcome(AbsSender sender, long group, long user, String name, GroupInfoWithBLOBs settings)
            throws TelegramApiException {
        if (!StringUtils.hasText(settings.getKeywords())) return;
        String[] rules = settings.getKeywords().split("\\n{2,}");
        for (int index = rules.length - 1; index >= 0; index--) {
            String raw = rules[index];
            if (!raw.contains("&&welcome=")) continue;
            KeywordsFormat rule = parseLegacy(raw);
            if (rule == null) continue;
            String delay = rule.getRuleMap().get("DelWelcome");
            if (delay == null || !delay.matches("[0-9]{1,9}")) continue;
            KeywordsFormat content = new KeywordsFormat();
            content.setKeywordsButtons(rule.getKeywordsButtons());
            content.setReplyText(rule.getReplyText()
                    .replace("@userId", String.format("<b><a href=\"tg://user?id=%d\">%s</a></b>", user, ManagementMenu.escape(name)))
                    .replace("@groupName", "<b>" + ManagementMenu.escape(settings.getGroupname()) + "</b>"));
            content.setVideoUrl(rule.getVideoUrl());
            content.setPhotoUrl(rule.getPhotoUrl());
            Object message = sendContent.createGroupMessage(Long.toString(group), content, "html");
            if (message instanceof SendMessage text) text.setDisableWebPagePreview(true);
            community.publishWelcome(sender, group, message, Integer.parseInt(delay));
            return;
        }
    }

    static KeywordsFormat matchNameRule(GroupInfoWithBLOBs settings, String first, String last) {
        if (settings == null || !"open".equals(settings.getIntogroupusernamecheckflag())
                || !StringUtils.hasText(settings.getKeywords()) || !settings.getKeywords().contains("&&intoGroupBan=")) return null;
        first = first == null ? "" : first;
        last = last == null ? "" : last;
        for (String raw : settings.getKeywords().split("\\n{2,}")) {
            if (!raw.contains("&&intoGroupBan=")) continue;
            KeywordsFormat rule = parseLegacy(raw);
            if (rule == null || !rule.getRuleMap().containsKey("DelIntoGroupBan")) continue;
            try {
                Pattern pattern = Pattern.compile(rule.getRegex());
                if (pattern.matcher(first).find() || pattern.matcher(last).find() || pattern.matcher(first + last).find()) return rule;
            } catch (java.util.regex.PatternSyntaxException ignored) {
                // A malformed legacy rule must not suppress subsequent valid rules.
            }
        }
        return null;
    }

    private static KeywordsFormat parseLegacy(String raw) {
        try {
            return new KeywordsFormat(raw.trim());
        } catch (IndexOutOfBoundsException e) {
            return null;
        }
    }

    public boolean intoGroupNameCheck(AbsSender sender, Long userId, Long chatId, GroupInfoWithBLOBs groupInfoWithBLOBs, String firstName, String lastName) {
        return intoGroupNameCheck(sender, userId, chatId, groupInfoWithBLOBs, firstName, lastName, null);
    }

    public boolean intoGroupNameCheck(AbsSender sender, Long userId, Long chatId, GroupInfoWithBLOBs groupInfoWithBLOBs,
                                      String firstName, String lastName, Integer messageId) {
        KeywordsFormat keywordFormat = matchNameRule(groupInfoWithBLOBs, firstName, lastName);
        if (keywordFormat != null) {
            String action = messageId == null ? "永久禁言" : "永久禁言并删除消息";
            if (dryRun != null && dryRun.preview(chatId.toString(), userId, messageId, "成员名称规则", action)) return false;
            restrictOrUnrestrictUser.restrictUser(sender, userId, chatId.toString(), 0L);
            KeywordsFormat content = new KeywordsFormat();
            content.setReplyText(keywordFormat.getReplyText()
                    .replace("@userId", String.format("<b><a href=\"tg://user?id=%d\">%s</a></b>", userId, ManagementMenu.escape(firstName)))
                    .replace("@groupName", "<b>" + ManagementMenu.escape(groupInfoWithBLOBs.getGroupname()) + "</b>"));
            var buttons = keywordFormat.getKeywordsButtons();
            if (buttons != null && !buttons.isEmpty()) {
                content.setKeywordsButtons(Collections.singletonList(buttons.get(0).replace("@singleUserId", userId.toString())));
            }
            SendMessage notice = (SendMessage) sendContent.createGroupMessage(chatId.toString(), content, "html");
            notice.setDisableWebPagePreview(true);
            String msgId = timerDelete.sendTimedMessage(sender, notice,
                    Integer.parseInt(keywordFormat.getRuleMap().get("DelIntoGroupBan")));
            if (StringUtils.hasText(msgId)) {
                captchaManagerCacheMap.updateUserMapping(userId.toString(), chatId.toString(), 0, Integer.valueOf(msgId));
            }
            return true;
        }
        return false;
    }

}
