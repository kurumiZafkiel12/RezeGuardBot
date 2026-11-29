package top.rezeguard.bot;

import cn.hutool.core.util.StrUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.messageorigin.MessageOriginUser;
import lombok.extern.slf4j.Slf4j;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.ExternalReplyInfo;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.messageorigin.MessageOrigin;
import org.telegram.telegrambots.meta.api.objects.messageorigin.MessageOriginChannel;
import org.telegram.telegrambots.meta.api.objects.messageorigin.MessageOriginChat;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.callBack.deleteRuleCallBack.DeleteSingleRuleByKeyWord;
import top.rezeguard.callBack.replyRuleCallBack.AddAutoReplyRule;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.handleService.*;
import top.rezeguard.scheduledTasks.HandleOption;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.MatchList;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.groupCaptch.*;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;
import top.rezeguard.utils.ruleCacheMap.DeleteRuleCacheMap;
import top.rezeguard.wordCloud.MessageService;
import top.rezeguard.wordCloud.WordCloudGenerator;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.IntStream;

@Slf4j
@Component
public class CommonFunction {
    private final Map<Long, Boolean> groupFlags = new ConcurrentHashMap<>();

    @Autowired
    private CheckUser checkUser;

    @Autowired
    private ClearOtherInfo clearOtherInfo;

    @Autowired
    private MatchList matchList;

    @Autowired
    private MessageHandle messageHandle;

    @Autowired
    private NewMemberIntoGroup newMemberIntoGroup;

    @Autowired
    private AntiRaidService antiRaidService;

    @Autowired private ReportInbox reportInbox;
    @Autowired private ModerationRules moderationRules;
    @Autowired private GroupGuardPolicyService groupGuardPolicyService;
    @Autowired private AdminModerationCommands adminModerationCommands;
    @Autowired private SuperAntiAdService superAntiAdService;

    @Autowired
    private EmojiCaptchaService emojiCaptchaService;

    @Autowired
    private PendingVerificationGuard pendingVerificationGuard;

    @Autowired
    private HighDefenseVerification highDefenseVerification;

    @Autowired
    private BotHelper botHelper;

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private SendContent sendContent;

    @Autowired
    private AddRuleCacheMap addRuleCacheMap;

    @Autowired
    private DeleteRuleCacheMap deleteRuleCacheMap;

    @Autowired
    private AddAutoReplyRule addAutoReplyRule;

    @Autowired
    private MessageService messageService;

    @Autowired
    private WordCloudGenerator wordCloudGenerator;

    @Autowired
    private DeleteSingleRuleByKeyWord deleteSingleRuleByKeyWord;

    @Autowired
    private CaptchaGenerator captchaGenerator;

    @Autowired
    private CaptchaManager captchaManager;

    @Autowired
    private BotFirstIntoGroup botFirstIntoGroup;

    @Autowired
    private BanOrUnBan banOrUnBan;

    @Autowired
    private RestrictOrUnrestrictUser restrictOrUnrestrictUser;

    @Autowired
    private SetBot setBot;

    @Autowired
    private HandleOption handleOption;

    @Autowired
    private NightMode nightMode;

    @Autowired
    private ReportToOwner reportToOwner;

    @Autowired
    private AntiFloodService antiFloodService;

    @Autowired
    private SpamChannelBotService spamChannelBotService;

    @Autowired
    private FollowChannelVerification followChannelVerification;

    @Autowired
    private ThreadPoolTaskExecutor threadPoolTaskExecutor;

    private boolean checkTextMessage(AbsSender sender, Update update) throws TelegramApiException {
        if (setBot.adminSetBot(sender, update, update.getMessage().getChatId().toString())) {
            return true;
        } else if (banOrUnBan.banOption(sender, update)) {
            return true;
        } else if (banOrUnBan.dbanOption(sender, update)) {
            return true;
        } else if (banOrUnBan.unBanOption(sender, update)) {
            return true;
        } else if (restrictOrUnrestrictUser.muteOption(sender, update)) {
            return true;
        } else return restrictOrUnrestrictUser.unMuteOption(sender, update);
    }

    /**
     * 私有拦截函数：若消息引用了“外部群/频道”的内容，且其 chatId ≠ 当前群的 chatId，则静默删除并返回 true。
     * 兼容：
     * 1) ExternalReplyInfo.getChat() 直接给出被引消息所在 chat；
     * 2) ExternalReplyInfo.getOrigin() 为 MessageOriginChannel/MessageOriginChat 时的兜底提取。
     */
    private boolean deleteIfExternalQuote(AbsSender sender, Update update) throws TelegramApiException {
        if (update == null) return false;
        Message msg = update.getMessage();
        if (msg == null) return false;

        ExternalReplyInfo ext = msg.getExternalReplyInfo();
        if (ext == null) return false;

        Long currentChatId = msg.getChatId();
        Long externalChatId = null;

        // 1) 首选：ExternalReplyInfo.chat
        if (ext.getChat() != null) {
            externalChatId = ext.getChat().getId();
        }

        // 2) 兜底：从 origin 中提取
        if (externalChatId == null && ext.getOrigin() != null) {
            MessageOrigin origin = ext.getOrigin();
            if (origin instanceof MessageOriginChannel) {
                // Channel 场景使用 getChat()
                if (((MessageOriginChannel) origin).getChat() != null) {
                    externalChatId = ((MessageOriginChannel) origin).getChat().getId();
                }
            } else if (origin instanceof MessageOriginChat) {
                // Chat 场景使用 getSenderChat()（没有 getChat()）
                if (((MessageOriginChat) origin).getSenderChat() != null) {
                    externalChatId = ((MessageOriginChat) origin).getSenderChat().getId();
                }
            }
            // 其他类型（User/HiddenUser/Bot）通常无法拿到 chatId，忽略
        }

        if (externalChatId != null && !externalChatId.equals(currentChatId)) {
            // 静默删除，不进行任何提示
            sender.execute(new DeleteMessage(currentChatId.toString(), msg.getMessageId()));
            return true;
        }
        return false;
    }

    private boolean moderateBotMessage(AbsSender sender, Update update) {
        Message message = update.getMessage();
        // Bot 来源与正文、图片、按钮等内容类型无关。
        User author = message.getFrom();
        boolean directBot = message.getSenderChat() == null && isBot(author);
        boolean forwardedBot = isBot(message.getForwardFrom())
                || (message.getForwardOrigin() instanceof MessageOriginUser
                    && isBot(((MessageOriginUser) message.getForwardOrigin()).getSenderUser()));
        if (!directBot && !forwardedBot && !isBot(message.getViaBot())) {
            return false;
        }
        deleteUnlessGroupAdmin(sender, update, "Bot消息");
        return true;
    }

    boolean moderateContactMessage(AbsSender sender, Update update) {
        if (!update.getMessage().hasContact()) {
            return false;
        }
        // 群内普通成员发送或转发的联系人卡片直接删除，不读取卡片内容。
        deleteUnlessGroupAdmin(sender, update, "联系人卡片");
        return true;
    }

    private void deleteUnlessGroupAdmin(AbsSender sender, Update update, String messageType) {
        Message message = update.getMessage();
        String chatId = message.getChatId().toString();
        // 本群匿名管理员以本群身份发言；频道马甲不享受此豁免。
        if (message.getSenderChat() != null && message.getChatId().equals(message.getSenderChat().getId())) {
            return;
        }
        try {
            if (message.getSenderChat() == null && message.getFrom() != null && checkUser.isGroupAdmin(sender, update)) {
                return;
            }
        } catch (TelegramApiException e) {
            log.warn("{}管理员身份查询失败：chatId={} messageId={}", messageType, chatId, message.getMessageId(), e);
            return;
        }
        try {
            if (!Boolean.TRUE.equals(sender.execute(new DeleteMessage(chatId, message.getMessageId())))) {
                log.warn("{}删除未确认：chatId={} messageId={}", messageType, chatId, message.getMessageId());
            }
        } catch (TelegramApiException e) {
            log.warn("{}删除失败：chatId={} messageId={}", messageType, chatId, message.getMessageId(), e);
        }
    }

    private static boolean isBot(User user) {
        return user != null && Boolean.TRUE.equals(user.getIsBot());
    }

    static String startPayload(String text, String botName) {
        if (text == null) {
            return null;
        }
        String[] parts = text.trim().split("\\s+", 2);
        if (!"/start".equals(parts[0]) && !("/start@" + botName).equalsIgnoreCase(parts[0])) {
            return null;
        }
        return parts.length == 2 ? parts[1] : "";
    }

    private final ReentrantLock[] privateChatLocks = IntStream.range(0, 64)
            .mapToObj(i -> new ReentrantLock()).toArray(ReentrantLock[]::new);

    private ReentrantLock privateChatLock(Update update) {
        Long chatId = null;
        if (update.hasMessage() && update.getMessage().getChat().isUserChat()) {
            chatId = update.getMessage().getChatId();
        } else if (update.hasCallbackQuery() && update.getCallbackQuery().getMessage() != null) {
            Long callbackChat = update.getCallbackQuery().getMessage().getChatId();
            if (callbackChat.equals(update.getCallbackQuery().getFrom().getId())) {
                chatId = callbackChat;
            }
        }
        return chatId == null ? null : privateChatLocks[Math.floorMod(chatId.hashCode(), privateChatLocks.length)];
    }

    private final Map<Long, CompletableFuture<Void>> groupWork = new ConcurrentHashMap<>();

    private void executeGroupOrdered(Update update, Runnable action) {
        Long group = null;
        Message message = update.hasMessage() ? update.getMessage() : update.getEditedMessage();
        if (message != null && message.getChat().isSuperGroupChat()) {
            group = message.getChatId();
        } else if (update.getChatMember() != null && update.getChatMember().getChat().isSuperGroupChat()) {
            group = update.getChatMember().getChat().getId();
        }
        if (group == null || !HighDefenseVerification.enabled(groupInfoService.selAllByGroupId(group.toString()))) {
            threadPoolTaskExecutor.execute(action);
            return;
        }
        long groupId = group;
        CompletableFuture<Void> next = groupWork.compute(groupId, (key, previous) ->
                (previous == null ? CompletableFuture.completedFuture(null) : previous.handle((value, error) -> null))
                        .thenRunAsync(action, threadPoolTaskExecutor));
        next.whenComplete((value, error) -> {
            groupWork.remove(groupId, next);
            if (error != null) log.error("群消息处理失败：group={}", groupId, error);
        });
    }

    private void executeModeration(AbsSender sender, Update update, Runnable action) {
        Message message = update.hasMessage() ? update.getMessage() : update.getEditedMessage();
        if (message != null && message.getChat().isSuperGroupChat()
                && HighDefenseVerification.enabled(groupInfoService.selAllByGroupId(message.getChatId().toString()))) {
            executeGroupOrdered(update, () -> {
                if (!highDefenseVerification.intercept(sender, message)) {
                    threadPoolTaskExecutor.execute(action);
                }
            });
        } else {
            threadPoolTaskExecutor.execute(action);
        }
    }

    private boolean checkModerationRules(AbsSender sender, Update update) throws TelegramApiException {
        if (moderationRules.check(sender, update)) return true;
        java.util.List<KeywordsFormat> rules = matchList.createBanKeyDeleteOptionList(update);
        return rules != null && messageHandle.processUserMessage(sender, update, rules);
    }

    public void mainFunc(AbsSender sender, Update update) {
        executeModeration(sender, update, () -> {
            try {
                if ((update.hasMessage() && (update.getMessage().getChat().isGroupChat() || update.getMessage().getChat().isSuperGroupChat()))
                        || (update.hasEditedMessage() && (update.getEditedMessage().getChat().isGroupChat() || update.getEditedMessage().getChat().isSuperGroupChat()))
                ) {
                    if (!update.hasMessage() && update.hasEditedMessage()) {
                        update.setMessage(update.getEditedMessage());
                    }

                    if (moderateContactMessage(sender, update) || moderateBotMessage(sender, update)) {
                        return;
                    }

                    // ★ 先行拦截：检测跨群/频道引用，发现则直接删除并返回
                    if (deleteIfExternalQuote(sender, update)) {
                        return;
                    }

                    GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(update.getMessage().getChatId().toString());
                    if (groupInfoWithBLOBs != null) {
                        Long chatId = update.getMessage().getChatId();
                        String groupName = update.getMessage().getChat().getTitle();
                        groupFlags.putIfAbsent(chatId, true);
                        Boolean flag = groupFlags.get(chatId);
                        if (flag != null && flag) {
                            String keyWords = groupInfoWithBLOBs.getKeywords();
                            if (StringUtils.hasText(keyWords)) {
                                handleOption.ruleHandle(sender, chatId.toString(), groupName, keyWords);
                            }
                            groupFlags.put(chatId, false);
                        }
                        if ("open".equals(groupInfoWithBLOBs.getCansendmediaflag())) {
                            if (nightMode.deleteMedia(sender, update)) {
                                return;
                            }
                        }
                    }
                    if (spamChannelBotService.checkChannelOption(sender, update)) {
                        if (update.getMessage().hasText()) {
                            checkTextMessage(sender, update);
                        }
                        return;
                    }
                    antiFloodService.checkFlood(sender, update);
                    if (update.getMessage().hasText()) {
                        String lastName = update.getMessage().getFrom().getLastName();
                        if (lastName == null) {
                            lastName = "";
                        }
                        if (newMemberIntoGroup.intoGroupNameCheck(sender, update.getMessage().getFrom().getId(), update.getMessage().getChatId(), groupInfoWithBLOBs, update.getMessage().getFrom().getFirstName(), lastName)) {
                            sender.execute(new DeleteMessage(update.getMessage().getChatId().toString(), update.getMessage().getMessageId()));
                            return;
                        }
                        if (adminModerationCommands.handleGroupCommand(sender, update)
                                || reportInbox.onGroupMessage(sender, update.getMessage(), BaseInfo.getBotName())
                                || checkTextMessage(sender, update)) {
                            return;
                        } else if (reportToOwner.haddle(sender, update)) {
                            return;
                        }
                        // 未完成入群验证的发言拦截(渐进式验证)
                        if (pendingVerificationGuard.check(sender, update)) {
                            return;
                        }
                        if (groupGuardPolicyService.checkAndEnforce(sender, update)
                                || superAntiAdService.checkAndEnforce(sender, update)) {
                            return;
                        }
                        String text = update.getMessage().getText();
                        if (text.regionMatches(true, 0, "/testverify", 0, "/testverify".length())
                                && ("/testverify".equalsIgnoreCase(text.trim())
                                || ("/testverify@" + BaseInfo.getBotName()).equalsIgnoreCase(text.trim()))) {
                            botHelper.offerVerificationPreview(sender, update);
                            return;
                        }
                        if (text.startsWith("/start")) {
                            String payload = startPayload(text, BaseInfo.getBotName());
                            if ("".equals(payload) || "start".equals(payload)) {
                                botHelper.sendGroupStart(sender, update, groupInfoWithBLOBs);
                                return;
                            }
                        }
                        checkModerationRules(sender, update);
                        clearOtherInfo.clearBotCommand(sender, update);
                        return;
                }
                    // 未完成入群验证的媒体消息拦截(渐进式验证)
                    if (pendingVerificationGuard.check(sender, update)) {
                        return;
                    }
                    if (groupGuardPolicyService.checkAndEnforce(sender, update)
                            || superAntiAdService.checkAndEnforce(sender, update)) {
                        return;
                    }
                    if (StringUtils.hasText(update.getMessage().getCaption())) {
                        checkModerationRules(sender, update);
                    }
                    clearOtherInfo.clearAdviceInfo(sender, update);
                }
            } catch (TelegramApiException e) {
                throw new RuntimeException(e);
            }
        });

        executeGroupOrdered(update, () -> {
            ReentrantLock privateLock = privateChatLock(update);
            if (privateLock != null) privateLock.lock();
            try {
                if (update.getChatMember() != null && update.getChatMember().getChat().isSuperGroupChat()) {
                    org.telegram.telegrambots.meta.api.objects.ChatMemberUpdated memberUpdate = update.getChatMember();
                    String status = memberUpdate.getNewChatMember().getStatus();
                    if (("left".equals(status) || "kicked".equals(status))
                            && HighDefenseVerification.enabled(groupInfoService.selAllByGroupId(memberUpdate.getChat().getId().toString()))) {
                        highDefenseVerification.left(sender, memberUpdate.getChat().getId(),
                                memberUpdate.getNewChatMember().getUser().getId(), memberUpdate.getDate());
                    }
                }
                if (update.hasMessage() && update.getMessage().getChat().isSuperGroupChat()
                        && update.getMessage().getLeftChatMember() != null
                        && HighDefenseVerification.enabled(groupInfoService.selAllByGroupId(update.getMessage().getChatId().toString()))) {
                    highDefenseVerification.left(sender, update.getMessage().getChatId(),
                            update.getMessage().getLeftChatMember().getId(), update.getMessage().getDate());
                }

                //检测新入群用户且状态正常的用户
                if (update.getChatMember() != null && ("left".equals(update.getChatMember().getOldChatMember().getStatus())
                        || "kicked".equals(update.getChatMember().getOldChatMember().getStatus())) && "member".equals(update.getChatMember().getNewChatMember().getStatus()) && (update.getChatMember().getChat().isGroupChat() || update.getChatMember().getChat().isSuperGroupChat())) {
                    // Anti-Raid 统计与 raid 模式接管
                    antiRaidService.checkRaid(sender, update);
                    newMemberIntoGroup.handleMessage(sender, update, null);
                }

                //检测新入群Bot
                if (update.hasMessage() && (update.getMessage().getNewChatMembers() != null && !update.getMessage().getNewChatMembers().isEmpty()) && (update.getMessage().getChat().isGroupChat() || update.getMessage().getChat().isSuperGroupChat())) {
                    botFirstIntoGroup.handleMessage(sender, update);
                    Long group = update.getMessage().getChatId();
                    if (update.getMessage().getChat().isSuperGroupChat()
                            && HighDefenseVerification.enabled(groupInfoService.selAllByGroupId(group.toString()))) {
                        for (User newMember : update.getMessage().getNewChatMembers()) {
                            if (!Boolean.TRUE.equals(newMember.getIsBot())) {
                                antiRaidService.checkRaid(sender, group, newMember, update.getMessage().getDate());
                                newMemberIntoGroup.handleMessage(sender, update, newMember);
                            }
                        }
                    }
                }

                if (update.hasMessage() && update.getMessage().getText() != null && update.getMessage().getChat().isUserChat()) {

                    String payload = startPayload(update.getMessage().getText(), BaseInfo.getBotName());
                    if (payload != null && payload.matches("_groupId-?\\d+")) {
                        botHelper.openBoundGroup(sender, update, payload.substring("_groupId".length()));
                    } else if (payload != null && payload.matches("_previewVerify-?[0-9]{1,19}")) {
                        botHelper.openVerificationPreview(sender, update, payload.substring("_previewVerify".length()));
                    } else if (payload != null && payload.matches("_intoGroupInfo-?\\d+and\\d+")) {
                        String[] idGroup = payload.substring("_intoGroupInfo".length()).split("and", 2);
                        String chatId = idGroup[0];
                        String userId = idGroup[1];
                        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(chatId);
                        if (update.getMessage().getFrom().getId().toString().equals(userId) && groupInfoWithBLOBs != null && "open".equals(groupInfoWithBLOBs.getIntogroupcheckflag())) {
                            if ("compute".equals(groupInfoWithBLOBs.getCaptchamode())) {
                                captchaGenerator.sendCaptcha(sender, update, chatId);
                            } else if ("joinChannel".equals(groupInfoWithBLOBs.getCaptchamode())) {
                                followChannelVerification.sendCaptcha(sender, update, chatId);
                            } else if ("emoji".equals(groupInfoWithBLOBs.getCaptchamode())) {
                                emojiCaptchaService.sendCaptcha(sender, update, chatId);
                            } else if (HighDefenseVerification.MODE.equals(groupInfoWithBLOBs.getCaptchamode())) {
                                highDefenseVerification.open(sender, Long.parseLong(chatId), Long.parseLong(userId));
                            }
                        } else {
                            sender.execute(sendContent.messageText(update, "❌这不是你的验证"));
                        }
                    } else if ("".equals(payload)) {
                        botHelper.sendPrivateHome(sender, update);
                    } else if (payload != null) {
                        sender.execute(sendContent.messageText(update, "这个链接无法打开。发送 /start 返回主菜单。"));
                    } else {
                        if (botHelper.handleModerationCommand(sender, update)) return;
                        String userId = update.getMessage().getFrom().getId().toString();
                        boolean addingRule = "allow".equals(addRuleCacheMap.getKeywordsFlagForUser(userId));
                        boolean deletingRule = "candelete".equals(deleteRuleCacheMap.getDeleteKeywordFlagMap(userId));
                        if ((addingRule || deletingRule) && !botHelper.canUseSettings(sender, Long.parseLong(userId))) {
                            sender.execute(sendContent.messageText(update, "无法继续编辑，请从 /start 重新打开群设置。"));
                        } else if (addingRule) {
                            addAutoReplyRule.addNewRule(sender, update);
                        } else if (deletingRule) {
                            deleteSingleRuleByKeyWord.DeleteOption(sender, update);
                        } else if (StringUtils.hasText(captchaManager.getAnswerForUser(userId))) {
                            captchaGenerator.answerReplyhandle(sender, update);
                        }
                    }

                }

                if (update.hasCallbackQuery()) {
                    botHelper.handleCallbackQuery(sender, update);
                }
            } catch (TelegramApiException e) {
                throw new RuntimeException(e);
            } finally {
                if (privateLock != null) privateLock.unlock();
            }
        });

        threadPoolTaskExecutor.execute(() -> {
            try {
                if ((update.hasMessage() && (update.getMessage().getChat().isGroupChat() || update.getMessage().getChat().isSuperGroupChat()))
                        || (update.hasEditedMessage() && (update.getEditedMessage().getChat().isGroupChat() || update.getEditedMessage().getChat().isSuperGroupChat()))
                ) {
                    if (!update.hasMessage() && update.hasEditedMessage()) {
                        update.setMessage(update.getEditedMessage());
                    }

                    Long userId = update.getMessage().getFrom().getId();
                    String userName = StrUtil.concat(true, update.getMessage().getFrom().getFirstName(), update.getMessage().getFrom().getLastName());
                    String text = update.getMessage().getText();
                    Long chatId = update.getMessage().getChat().getId();
                    String chatName = update.getMessage().getChat().getTitle();
                    String timeContent = LocalDate.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("yyyyMMdd"));

                    if (("/rank".equals(update.getMessage().getText()) || ("/rank@" + BaseInfo.getBotName()).equals(update.getMessage().getText())) && ("GroupAnonymousBot".equals(update.getMessage().getFrom().getUserName()) || checkUser.isGroupChannel(sender, update) || checkUser.isChatOwner(sender, update))) {
                        wordCloudGenerator.generateAndSendWordCloud(sender, chatId.toString(), chatName, timeContent);
                        sender.execute(new DeleteMessage(chatId.toString(), update.getMessage().getMessageId()));
                    } else if ("/rank".equals(update.getMessage().getText()) || ("/rank@" + BaseInfo.getBotName()).equals(update.getMessage().getText())) {
                        sender.execute(new DeleteMessage(chatId.toString(), update.getMessage().getMessageId()));
                    } else {
                        messageService.recordMessage(chatId, chatName, userId, userName, text, timeContent);
                    }
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

    }

}
