package top.rezeguard.handleService;

import com.pig4cloud.captcha.SpecCaptcha;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageCaption;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.ChatPermissions;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberRestricted;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.GroupInfo;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.sqlService.HighDefenseVerificationStore;
import top.rezeguard.sqlService.HighDefenseVerificationStore.Session;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

@Slf4j
@Service
public class HighDefenseVerification {
    public static final String MODE = "highDefense";
    static final String CALLBACK = "verify:";
    private static final int CHALLENGE_SECONDS = 120;
    private static final int MUTE_SECONDS = 600;
    private static final int RETRY_SECONDS = 15;
    private static final int MAX_ATTEMPTS = 3;

    private final HighDefenseVerificationStore store;
    private final GroupInfoService groups;
    private final BotRecordService records;
    private final TaskScheduler scheduler;
    private final Map<Long, Session> previews = new ConcurrentHashMap<>();
    private final Object[] locks = IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();

    public HighDefenseVerification(HighDefenseVerificationStore store, GroupInfoService groups,
                                   BotRecordService records, TaskScheduler scheduler) {
        this.store = store;
        this.groups = groups;
        this.records = records;
        this.scheduler = scheduler;
    }

    public static boolean enabled(GroupInfo group) {
        return group != null && "open".equals(group.getIntogroupcheckflag()) && MODE.equals(group.getCaptchamode());
    }

    public void initialize() {
        store.initialize();
        store.reconcileDisabledGroups(now());
    }

    public void startRetries(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> {
            for (long[] key : store.due(now())) {
                synchronized (lock(key[0], key[1])) {
                    Session session = store.find(key[0], key[1]);
                    if (session != null && ("release".equals(session.state) || "cancel".equals(session.state))
                            && release(sender, key[0], key[1], session) && "release".equals(session.state)) {
                        finishPrivate(sender, key[0], key[1], session.privateMessage);
                    }
                }
            }
        }, RETRY_SECONDS * 1000L);
    }

    public void cancelGroup(long group) {
        store.cancelGroup(group, now());
    }

    static boolean duplicateJoin(Session session, long eventAt) {
        if (session == null) return false;
        if (eventAt < session.joinedAt) return true;
        return !"left".equals(session.state) && eventAt - session.joinedAt <= 10;
    }

    public void joined(AbsSender sender, long group, long user, long eventAt) throws TelegramApiException {
        synchronized (lock(group, user)) {
            if (!enabled(groups.selAllByGroupId(Long.toString(group)))) return;
            Session session = store.find(group, user);
            if (duplicateJoin(session, eventAt)) {
                if (!"pending".equals(session.state) || session.notice != 0 || session.followup != 0) return;
            } else {
                store.begin(group, user, eventAt);
            }
            if (!restrictPending(sender, group, user)) return;
            sendEntry(sender, group, user);
        }
    }

    public void left(AbsSender sender, long group, long user, long eventAt) {
        synchronized (lock(group, user)) {
            Session session = store.find(group, user);
            if (session == null || eventAt < session.joinedAt || "left".equals(session.state)) return;
            store.leave(group, user, eventAt);
            delete(sender, group, session.notice);
            delete(sender, group, session.followup);
        }
    }

    public boolean intercept(AbsSender sender, Message message) {
        if (!message.getChat().isSuperGroupChat() || message.getFrom() == null || message.getSenderChat() != null
                || Boolean.TRUE.equals(message.getFrom().getIsBot()) || message.getLeftChatMember() != null
                || (message.getNewChatMembers() != null && !message.getNewChatMembers().isEmpty())) {
            return false;
        }
        long group = message.getChatId();
        long user = message.getFrom().getId();
        synchronized (lock(group, user)) {
            Session session = store.find(group, user);
            if (session == null || !"pending".equals(session.state)
                    || (message.getDate() != null && message.getDate() < session.joinedAt)) return false;
            if (!restrictPending(sender, group, user)) return false;
            delete(sender, group, message.getMessageId());
            if (session.notice == 0) {
                try {
                    sendEntry(sender, group, user);
                } catch (TelegramApiException e) {
                    log.warn("高防验证入口发送失败：group={}, user={}", group, user, e);
                }
            }
            return true;
        }
    }

    // False means Telegram confirmed the sender is outside the scope of this gate.
    private boolean restrictPending(AbsSender sender, long group, long user) {
        try {
            String status = member(sender, group, user).getStatus();
            if ("member".equals(status)) {
                int until = Math.toIntExact(now() + MUTE_SECONDS);
                if (!store.setMute(group, user, until)) return false;
                if (!setPermission(sender, group, user, false, until)) {
                    log.warn("高防验证禁言未确认：group={}, user={}", group, user);
                }
            } else if (!"restricted".equals(status)) {
                return false;
            }
        } catch (TelegramApiException e) {
            log.warn("高防验证禁言失败：group={}, user={}", group, user, e);
        }
        return true;
    }

    public String status(long group) {
        Map<String, Integer> counts = store.activeCounts(group);
        return "待验证 " + counts.getOrDefault("pending", 0)
                + " · 待恢复发言 " + counts.getOrDefault("release", 0)
                + " · 清理中 " + counts.getOrDefault("cancel", 0);
    }

    List<Long> pendingGroups(long user) {
        return store.pendingGroups(user);
    }

    static String entryUrl(long group, long user) {
        return "https://t.me/" + BaseInfo.getBotName() + "?start=_intoGroupInfo" + group + "and" + user;
    }

    public void open(AbsSender sender, long group, long user) throws TelegramApiException {
        synchronized (lock(group, user)) {
            Session session = store.find(group, user);
            if (session == null || !"pending".equals(session.state) || !enabled(groups.selAllByGroupId(Long.toString(group)))) {
                String status = session == null ? "" : session.state;
                tell(sender, user, "release".equals(status) ? "验证码正确，正在恢复发言权限。"
                        : "done".equals(status) ? "你已完成「" + groupName(group) + "」的验证。"
                        : "「" + groupName(group) + "」当前没有需要你完成的验证。");
                return;
            }
            int previous = session.privateMessage;
            Session challenge = showChallenge(sender, group, user, session);
            store.trackPrivate(group, user, challenge.privateMessage);
            delete(sender, user, previous);
        }
    }

    public void preview(AbsSender sender, long user) throws TelegramApiException {
        synchronized (lock(0, user)) {
            previews.entrySet().removeIf(entry -> entry.getValue().challengeUntil <= now());
            Session previous = previews.get(user);
            previews.put(user, showChallenge(sender, 0, user, new Session()));
            if (previous != null) delete(sender, user, previous.privateMessage);
        }
    }

    public void callback(AbsSender sender, CallbackQuery query) throws TelegramApiException {
        if (query.getMessage() == null || query.getFrom() == null
                || !query.getFrom().getId().equals(query.getMessage().getChatId())) {
            answerCallback(sender, query, "请在机器人私聊完成验证。");
            return;
        }
        String[] data = query.getData().split(":", -1);
        long group;
        if (data.length != 4 || !data[3].matches("[0-9cr]") || !data[2].matches("[0-9]{1,6}")) {
            answerCallback(sender, query, "验证入口无效。");
            return;
        }
        try {
            group = Long.parseLong(data[1]);
        } catch (NumberFormatException e) {
            answerCallback(sender, query, "验证入口无效。");
            return;
        }
        long user = query.getFrom().getId();
        synchronized (lock(group, user)) {
            boolean preview = group == 0;
            Session session = preview ? previews.get(user) : store.find(group, user);
            int message = query.getMessage().getMessageId();
            if (session == null || session.privateMessage != message || !isKeypadChallenge(session)
                    || (!preview && (!"pending".equals(session.state)
                    || !enabled(groups.selAllByGroupId(Long.toString(group)))))) {
                answerCallback(sender, query, "此题已失效，请从最新验证入口继续。");
                return;
            }
            String[] progress = session.answer.split(":", -1);
            if (!progress[1].equals(data[2])) {
                answerCallback(sender, query, "请用最新键盘。界面没有更新时，可发 /start 继续。");
                return;
            }
            String operation = data[3];
            boolean expired = session.challengeUntil <= now();
            if (expired || "r".equals(operation)) {
                if (!expired && session.attempts >= MAX_ATTEMPTS) {
                    answerCallback(sender, query, "约 " + (session.challengeUntil - now()) + " 秒后可重新验证。");
                    return;
                }
                if (!expired && "r".equals(operation)) {
                    answerCallback(sender, query, "请继续使用当前验证码。");
                    return;
                }
                answerCallback(sender, query, "正在换一道题。");
                if (preview) preview(sender, user);
                else open(sender, group, user);
                return;
            }
            if (session.attempts >= MAX_ATTEMPTS) {
                answerCallback(sender, query, "约 " + (session.challengeUntil - now()) + " 秒后可重新验证。");
                return;
            }

            String entered = "c".equals(operation) ? "" : progress[2] + operation;
            int revision = Integer.parseInt(progress[1]) + 1;
            answerCallback(sender, query, null);
            if (entered.equals(progress[0])) {
                if (preview) {
                    previews.remove(user);
                    edit(sender, user, message, "✅ 预览完成。正式验证会检查并恢复发言权限。", null);
                } else {
                    if (!store.queueRelease(group, user, now())) return;
                    boolean released = release(sender, group, user, session);
                    if (released) {
                        finishPrivate(sender, group, user, message);
                    } else {
                        edit(sender, user, message, "已答对「" + groupName(group) + "」的验证。正在恢复发言权限，完成后会在这里通知你。", null);
                    }
                }
                return;
            }
            boolean wrong = entered.length() == 4;
            int attempts = session.attempts + (wrong ? 1 : 0);
            if (wrong) entered = "";
            String answer = progress[0] + ":" + revision + ":" + entered;
            if (preview) {
                session.answer = answer;
                session.attempts = attempts;
            } else if (!store.updateProgress(group, user, message, answer, attempts)) {
                return;
            }
            String prefix = wrong ? "\n数字不匹配，剩余 " + (MAX_ATTEMPTS - attempts) + " 次。" : "";
            boolean locked = attempts >= MAX_ATTEMPTS;
            edit(sender, user, message, locked
                            ? "本轮次数已用完。等题目过期后，点下方按钮重新验证。"
                            : instructions(group, entered, prefix),
                    keyboard(group, revision, locked));
        }
    }

    private Session showChallenge(AbsSender sender, long group, long user, Session session) throws TelegramApiException {
        if (!isKeypadChallenge(session) || session.challengeUntil <= now()) {
            SpecCaptcha captcha = new SpecCaptcha(220, 75, 4);
            captcha.setCharType(SpecCaptcha.TYPE_ONLY_NUMBER);
            String encoded = captcha.toBase64();
            session.image = Base64.getDecoder().decode(encoded.substring(encoded.indexOf(',') + 1));
            session.answer = captcha.text() + ":0:";
            session.challengeUntil = now() + CHALLENGE_SECONDS;
            session.attempts = 0;
            if (group != 0) store.challenge(group, user, session.answer, session.image, session.challengeUntil);
        }
        String[] progress = session.answer.split(":", -1);
        boolean locked = session.attempts >= MAX_ATTEMPTS;
        SendPhoto photo = new SendPhoto();
        photo.setChatId(Long.toString(user));
        photo.setPhoto(new InputFile(new ByteArrayInputStream(session.image), "captcha.png"));
        photo.setCaption(locked ? "本轮次数已用完。等题目过期后，点下方按钮重新验证。"
                : instructions(group, progress[2], ""));
        photo.setReplyMarkup(keyboard(group, Integer.parseInt(progress[1]), locked));
        session.privateMessage = sender.execute(photo).getMessageId();
        return session;
    }

    private static boolean isKeypadChallenge(Session session) {
        return session.answer != null && session.answer.matches("[0-9]{4}:[0-9]{1,6}:[0-9]{0,3}")
                && session.image != null;
    }

    private String instructions(long group, String entered, String feedback) {
        return (group == 0 ? "高防验证预览" : "验证入群 · " + groupName(group))
                + "\n按图片顺序点击下方 4 个数字。输错可点「清空」。"
                + "\n已输入：" + (entered + "____").substring(0, 4) + feedback;
    }

    private InlineKeyboardMarkup keyboard(long group, int revision, boolean locked) {
        String prefix = CALLBACK + group + ":" + revision + ":";
        if (locked) return new InlineKeyboardMarkup(List.of(List.of(button("重新验证", prefix + "r"))));
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        for (int digit = 1; digit <= 9; digit += 3) {
            rows.add(List.of(button("" + digit, prefix + digit), button("" + (digit + 1), prefix + (digit + 1)),
                    button("" + (digit + 2), prefix + (digit + 2))));
        }
        rows.add(List.of(button("清空", prefix + "c"), button("0", prefix + "0")));
        return new InlineKeyboardMarkup(rows);
    }

    private InlineKeyboardButton button(String text, String callback) {
        return InlineKeyboardButton.builder().text(text).callbackData(callback).build();
    }

    private void edit(AbsSender sender, long user, int message, String caption, InlineKeyboardMarkup markup)
            throws TelegramApiException {
        sender.execute(EditMessageCaption.builder().chatId(Long.toString(user)).messageId(message)
                .caption(caption).replyMarkup(markup).build());
    }

    private void finishPrivate(AbsSender sender, long group, long user, int message) {
        String result = "✅ 已完成「" + groupName(group) + "」的验证。请返回群组。";
        if (message > 0) {
            try {
                edit(sender, user, message, result, null);
                return;
            } catch (TelegramApiException e) {
                log.debug("无法更新私聊验证码消息，发送验证结果通知", e);
            }
        }
        try {
            tell(sender, user, result);
        } catch (TelegramApiException e) {
            log.debug("高防验证完成通知发送失败", e);
        }
    }

    private void answerCallback(AbsSender sender, CallbackQuery query, String text) {
        try {
            sender.execute(AnswerCallbackQuery.builder().callbackQueryId(query.getId()).text(text).build());
        } catch (TelegramApiException e) {
            log.debug("验证按钮回执发送失败", e);
        }
    }

    String groupName(long group) {
        GroupInfo settings = groups.selAllByGroupId(Long.toString(group));
        String name = settings == null ? null : settings.getGroupname();
        return name == null || name.isBlank() ? "群组 " + group : name;
    }

    private boolean release(AbsSender sender, long group, long user, Session session) {
        try {
            if (session.muteUntil > now()) {
                ChatMember current = member(sender, group, user);
                if (ownsMute(session.muteUntil, current) && !setPermission(sender, group, user, true, 0)) {
                    store.deferRelease(group, user, now() + RETRY_SECONDS);
                    return false;
                }
            }
            if (!"cancel".equals(session.state)) {
                records.addUserRecord(Long.toString(group), Long.toString(user), Long.toString(session.joinedAt));
            }
            store.complete(group, user);
            delete(sender, group, session.notice);
            delete(sender, group, session.followup);
            return true;
        } catch (TelegramApiException | RuntimeException e) {
            store.deferRelease(group, user, now() + RETRY_SECONDS);
            log.warn("高防验证解禁待重试：group={}, user={}", group, user, e);
            return false;
        }
    }

    static boolean ownsMute(int until, ChatMember member) {
        return member instanceof ChatMemberRestricted
                && Objects.equals(((ChatMemberRestricted) member).getUntilDate(), until);
    }

    private ChatMember member(AbsSender sender, long group, long user) throws TelegramApiException {
        return sender.execute(GetChatMember.builder().chatId(Long.toString(group)).userId(user).build());
    }

    private boolean setPermission(AbsSender sender, long group, long user, boolean allow, int until)
            throws TelegramApiException {
        ChatPermissions permissions = new ChatPermissions();
        permissions.setCanSendMessages(allow);
        permissions.setCanSendAudios(allow);
        permissions.setCanSendDocuments(allow);
        permissions.setCanSendPhotos(allow);
        permissions.setCanSendVideos(allow);
        permissions.setCanSendVideoNotes(allow);
        permissions.setCanSendVoiceNotes(allow);
        permissions.setCanSendPolls(allow);
        permissions.setCanSendOtherMessages(allow);
        permissions.setCanAddWebPagePreviews(allow);
        permissions.setCanChangeInfo(allow);
        permissions.setCanInviteUsers(allow);
        permissions.setCanPinMessages(allow);
        permissions.setCanManageTopics(allow);
        RestrictChatMember request = new RestrictChatMember();
        request.setChatId(Long.toString(group));
        request.setUserId(user);
        request.setPermissions(permissions);
        if (!allow) request.setUntilDate(until);
        return Boolean.TRUE.equals(sender.execute(request));
    }

    private void delete(AbsSender sender, long group, int messageId) {
        if (messageId == 0) return;
        try {
            sender.execute(new DeleteMessage(Long.toString(group), messageId));
        } catch (TelegramApiException e) {
            log.debug("高防验证清理消息失败：group={}, message={}", group, messageId, e);
        }
    }

    private void sendEntry(AbsSender sender, long group, long user) throws TelegramApiException {
        InlineKeyboardButton entry = InlineKeyboardButton.builder().text("去私信验证").url(entryUrl(group, user)).build();
        SendMessage notice = SendMessage.builder().chatId(Long.toString(group)).parseMode("HTML")
                .text("<a href=\"tg://user?id=" + user + "\">新成员</a> · 入群验证")
                .replyMarkup(new InlineKeyboardMarkup(List.of(List.of(entry)))).build();
        store.trackNotice(group, user, sender.execute(notice).getMessageId());
    }

    private void tell(AbsSender sender, long user, String text) throws TelegramApiException {
        sender.execute(SendMessage.builder().chatId(Long.toString(user)).text(text).build());
    }

    private Object lock(long group, long user) {
        return locks[Math.floorMod(Objects.hash(group, user), locks.length)];
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }
}
