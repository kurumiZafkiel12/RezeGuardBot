package top.rezeguard.handleService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.send.SendVideo;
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
import top.rezeguard.utils.AdminList;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.BanOrUnBan;
import top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap;
import top.rezeguard.utils.groupCaptch.GroupMessageIdCacheMap;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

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

    @Autowired
    private GroupMessageIdCacheMap groupMessageIdCacheMap;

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
            } else if (joinerIsBot || isAdminJoin) {
                botRecordService.addUserRecord(chatId.toString(), userId.toString(), joinedTime);
            }
            return;
        }

        if (intoGroupNameCheck(sender, userId, chatId, groupInfoWithBLOBs, firstName, lastName)) {
            return;
        }

        if (groupInfoWithBLOBs != null && "close".equals(groupInfoWithBLOBs.getIntogroupcheckflag()) && "close".equals(groupInfoWithBLOBs.getIntogroupwelcomeflag())) {
            botRecordService.addUserRecord(chatId.toString(), userId.toString(), joinedTime);
        }

        if (groupInfoWithBLOBs != null && "close".equals(groupInfoWithBLOBs.getIntogroupcheckflag()) && "open".equals(groupInfoWithBLOBs.getIntogroupwelcomeflag())) {
            if (StringUtils.hasText(groupInfoWithBLOBs.getKeywords()) && groupInfoWithBLOBs.getKeywords().contains("&&welcome=")) {
                List<KeywordsFormat> keywordsFormatList = Arrays.stream(groupInfoWithBLOBs.getKeywords().split("\\n{2,}"))
                        .map(String::trim)
                        .map(KeywordsFormat::new)
                        .collect(Collectors.toList());
                for (KeywordsFormat keywordFormat : keywordsFormatList) {
                    Map<String, String> currentMap = keywordFormat.getRuleMap();
                    if (currentMap.containsKey("DelWelcome")) {
                        KeywordsFormat newKeyFormat = new KeywordsFormat();
                        newKeyFormat.setKeywordsButtons(keywordFormat.getKeywordsButtons());
                        String text = keywordFormat.getReplyText()
                                .replaceAll("@userId", String.format("<b><a href=\"tg://user?id=%d\">%s</a></b>", userId, firstName))
                                .replaceAll("@groupName", String.format("<b>%s</b>", groupInfoWithBLOBs.getGroupname()));
                        newKeyFormat.setReplyText(text);
                        if (keywordFormat.getVideoUrl() != null) {
                            newKeyFormat.setVideoUrl(keywordFormat.getVideoUrl());
                        } else if (keywordFormat.getPhotoUrl() != null) {
                            newKeyFormat.setPhotoUrl(keywordFormat.getPhotoUrl());
                        }
                        Object response = sendContent.createGroupMessage(chatId.toString(), newKeyFormat, "html");
                        String msgId;
                        if (keywordFormat.getPhotoUrl() != null) {
                            SendPhoto sendPhoto = (SendPhoto) response;
                            msgId = timerDelete.sendTimedMessage(sender, sendPhoto, Integer.parseInt(currentMap.get("DelWelcome")));
                        } else if (keywordFormat.getVideoUrl() != null) {
                            SendVideo sendVideo = (SendVideo) response;
                            msgId = timerDelete.sendTimedMessage(sender, sendVideo, Integer.parseInt(currentMap.get("DelWelcome")));
                        } else {
                            SendMessage sendMessage = (SendMessage) response;
                            sendMessage.setDisableWebPagePreview(true);
                            msgId = timerDelete.sendTimedMessage(sender, sendMessage, Integer.parseInt(currentMap.get("DelWelcome")));
                        }
                        if (groupMessageIdCacheMap.getMapSize() > 0) {
                            groupMessageIdCacheMap.deleteAllMessage(sender, chatId.toString());
                        }
                        groupMessageIdCacheMap.setGroupMessageId(chatId.toString(), Integer.valueOf(msgId));
                    }
                }
            }
            botRecordService.addUserRecord(chatId.toString(), userId.toString(), joinedTime);
        }

        if (groupInfoWithBLOBs != null && "open".equals(groupInfoWithBLOBs.getIntogroupcheckflag())) {
            if (joinerIsBot || isAdminJoin) {
                botRecordService.addUserRecord(chatId.toString(), userId.toString(), joinedTime);
                return;
            }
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

    public boolean intoGroupNameCheck(AbsSender sender, Long userId, Long chatId, GroupInfoWithBLOBs groupInfoWithBLOBs, String firstName, String lastName) {
        return intoGroupNameCheck(sender, userId, chatId, groupInfoWithBLOBs, firstName, lastName, null);
    }

    public boolean intoGroupNameCheck(AbsSender sender, Long userId, Long chatId, GroupInfoWithBLOBs groupInfoWithBLOBs,
                                      String firstName, String lastName, Integer messageId) {
        if (groupInfoWithBLOBs != null && "open".equals(groupInfoWithBLOBs.getIntogroupusernamecheckflag())) {
            if (StringUtils.hasText(groupInfoWithBLOBs.getKeywords()) && groupInfoWithBLOBs.getKeywords().contains("&&intoGroupBan=")) {
                List<KeywordsFormat> keywordsFormatList = Arrays.stream(groupInfoWithBLOBs.getKeywords().split("\\n{2,}"))
                        .map(String::trim)
                        .map(KeywordsFormat::new)
                        .collect(Collectors.toList());
                for (KeywordsFormat keywordFormat : keywordsFormatList) {
                    Map<String, String> currentMap = keywordFormat.getRuleMap();
                    if (currentMap.containsKey("DelIntoGroupBan")) {
                        String regex = keywordFormat.getRegex();
                        Pattern pattern = Pattern.compile(regex);
                        if (pattern.matcher(firstName).find() || pattern.matcher(lastName).find() || pattern.matcher(firstName + lastName).find()) {
                            String action = messageId == null ? "永久禁言" : "永久禁言并删除消息";
                            if (dryRun != null && dryRun.preview(chatId.toString(), userId, messageId, "成员名称规则", action)) {
                                return false;
                            }
                            restrictOrUnrestrictUser.restrictUser(sender, userId, chatId.toString(), 0L);
                            KeywordsFormat newKeyFormat = new KeywordsFormat();
                            newKeyFormat.setKeywordsButtons(keywordFormat.getKeywordsButtons());
                            String text = keywordFormat.getReplyText()
                                    .replaceAll("@userId", String.format("<b><a href=\"tg://user?id=%d\">%s</a></b>", userId, firstName))
                                    .replaceAll("@groupName", String.format("<b>%s</b>", groupInfoWithBLOBs.getGroupname()));
                            newKeyFormat.setReplyText(text);
                            newKeyFormat.setKeywordsButtons(Collections.singletonList(keywordFormat.getKeywordsButtons().get(0).replaceAll("@singleUserId", userId.toString())));
                            SendMessage sendMessage = (SendMessage) sendContent.createGroupMessage(chatId.toString(), newKeyFormat, "html");
                            sendMessage.setDisableWebPagePreview(true);
                            String msgId = timerDelete.sendTimedMessage(sender, sendMessage, Integer.parseInt(currentMap.get("DelIntoGroupBan")));
                            if (StringUtils.hasText(msgId)) {
                                captchaManagerCacheMap.updateUserMapping(userId.toString(), chatId.toString(), 0, Integer.valueOf(msgId));
                            }
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

}
