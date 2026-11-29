package top.rezeguard.handleService;

import com.pig4cloud.captcha.ArithmeticCaptcha;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.ChatPermissions;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberRestricted;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.GroupInfo;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.sqlService.HighDefenseVerificationStore;
import top.rezeguard.sqlService.HighDefenseVerificationStore.MessageKind;
import top.rezeguard.sqlService.HighDefenseVerificationStore.Session;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

@Slf4j
@Service
public class HighDefenseVerification {
    public static final String MODE = "highDefense";
    private static final int CHALLENGE_SECONDS = 120;
    private static final int MUTE_SECONDS = 600;
    private static final int RETRY_SECONDS = 15;

    private final HighDefenseVerificationStore store;
    private final GroupInfoService groups;
    private final BotRecordService records;
    private final TaskScheduler scheduler;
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
    }

    public void startRetries(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> {
            for (long[] key : store.due(now())) {
                synchronized (lock(key[0], key[1])) {
                    Session session = store.find(key[0], key[1]);
                    if (session != null && "release".equals(session.state)) {
                        if (release(sender, key[0], key[1], session)) {
                            try {
                                tell(sender, key[1], "高防验证已完成，机器人设置的临时限制已处理。");
                            } catch (TelegramApiException e) {
                                log.debug("高防验证完成通知发送失败", e);
                            }
                        }
                    }
                }
            }
        }, RETRY_SECONDS * 1000L);
    }

    static boolean duplicateJoin(Session session, long eventAt) {
        if (session == null) return false;
        if (eventAt < session.joinedAt) return true;
        return !"left".equals(session.state) && eventAt - session.joinedAt <= 10;
    }

    public void joined(AbsSender sender, long group, long user, long eventAt) throws TelegramApiException {
        synchronized (lock(group, user)) {
            Session session = store.find(group, user);
            if (duplicateJoin(session, eventAt)) {
                if (!"pending".equals(session.state) || session.notice != 0 || session.followup != 0) return;
            } else {
                store.begin(group, user, eventAt);
            }
            sendEntry(sender, group, user);
        }
    }

    public void left(long group, long user, long eventAt) {
        synchronized (lock(group, user)) {
            store.leave(group, user, eventAt);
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
            if (session == null || !"pending".equals(session.state)) return false;
            delete(sender, group, message.getMessageId());
            try {
                ChatMember member = member(sender, group, user);
                if ("member".equals(member.getStatus())) {
                    int until = Math.toIntExact(now() + MUTE_SECONDS);
                    store.setMute(group, user, until);
                    if (!setPermission(sender, group, user, false, until)) {
                        log.warn("高防验证禁言未确认：group={}, user={}", group, user);
                    }
                }
            } catch (TelegramApiException e) {
                log.warn("高防验证禁言失败：group={}, user={}", group, user, e);
            }
            if (session.notice == 0 || session.followup != 0) {
                try {
                    sendEntry(sender, group, user);
                    if (session.followup != 0) {
                        delete(sender, group, session.followup);
                        store.trackMessage(group, user, MessageKind.FOLLOWUP, 0);
                    }
                } catch (TelegramApiException e) {
                    log.warn("高防验证入口发送失败：group={}, user={}", group, user, e);
                }
            }
            return true;
        }
    }

    public void open(AbsSender sender, long group, long user) throws TelegramApiException {
        synchronized (lock(group, user)) {
            Session session = store.find(group, user);
            if (session == null || !"pending".equals(session.state)) {
                tell(sender, user, session != null && "release".equals(session.state)
                        ? "验证码正确，正在尝试恢复发言权限。" : "没有待完成的高防验证。");
                return;
            }
            if (session.attempts >= 5 && now() < session.challengeUntil) {
                tell(sender, user, "本轮重试次数已用完，验证码过期后可从群内入口重开。");
                return;
            }
            Session challenge = ensureChallenge(group, user, session);
            SendPhoto photo = photo(user, challenge.image, "请输入算术结果。如果同时验证多个群，请回复对应图片。");
            ForceReplyKeyboard keyboard = new ForceReplyKeyboard();
            keyboard.setForceReply(true);
            keyboard.setInputFieldPlaceholder("输入算术结果");
            photo.setReplyMarkup(keyboard);
            store.trackMessage(group, user, MessageKind.PRIVATE, sender.execute(photo).getMessageId());
        }
    }

    public boolean answer(AbsSender sender, Message message) throws TelegramApiException {
        Message reply = message.getReplyToMessage();
        long user = message.getFrom().getId();
        Long group;
        if (reply == null) {
            if (!message.getText().trim().matches("-?[0-9]{1,16}")) return false;
            List<Long> candidates = store.findPrivateChallenges(user);
            if (candidates.isEmpty()) return false;
            if (candidates.size() > 1) {
                tell(sender, user, "你有多个群的待完成验证。请使用 Telegram 的「回复」，把结果发给对应的验证码图片。");
                return true;
            }
            group = candidates.get(0);
        } else {
            if (reply.getFrom() == null || !Objects.equals(reply.getFrom().getId(), BaseInfo.getBotId())) return false;
            group = store.findByReply(user, reply.getMessageId());
            if (group == null) return false;
        }
        synchronized (lock(group, user)) {
            Session session = store.find(group, user);
            if (session == null || !"pending".equals(session.state)
                    || (reply != null && !group.equals(store.findByReply(user, reply.getMessageId())))) {
                tell(sender, user, "这个验证码已失效，请从群内入口重新打开。");
                return true;
            }
            if (!enabled(groups.selAllByGroupId(group.toString())) || session.challengeUntil <= now() || session.attempts >= 5) {
                tell(sender, user, "这个验证码已失效，请从群内入口重新打开。");
            } else if (!message.getText().trim().equals(session.answer)) {
                store.wrongAnswer(group, user);
                tell(sender, user, session.attempts == 4 ? "本轮机会已用完，请等验证码过期后重开。" : "结果不正确，请重试。");
            } else {
                store.queueRelease(group, user, now());
                boolean released = release(sender, group, user, session);
                tell(sender, user, released ? "验证通过。" : "验证码正确，正在重试恢复发言权限，请稍候。");
            }
        }
        return true;
    }

    private boolean release(AbsSender sender, long group, long user, Session session) {
        try {
            if (session.muteUntil > now()) {
                ChatMember current = member(sender, group, user);
                if (ownsMute(session.muteUntil, current) && !setPermission(sender, group, user, true, 0)) {
                    store.queueRelease(group, user, now() + RETRY_SECONDS);
                    return false;
                }
            }
            records.addUserRecord(Long.toString(group), Long.toString(user), Long.toString(session.joinedAt));
            store.complete(group, user);
            delete(sender, group, session.notice);
            delete(sender, group, session.followup);
            return true;
        } catch (TelegramApiException e) {
            store.queueRelease(group, user, now() + RETRY_SECONDS);
            log.warn("高防验证解禁待重试：group={}, user={}", group, user, e);
            return false;
        }
    }

    static boolean ownsMute(int until, ChatMember member) {
        return member instanceof ChatMemberRestricted
                && Objects.equals(((ChatMemberRestricted) member).getUntilDate(), until);
    }

    public void preview(AbsSender sender, long user) throws TelegramApiException {
        ArithmeticCaptcha captcha = newCaptcha();
        sender.execute(photo(user, captchaImage(captcha), "预览：正式验证时，请在私聊输入算术结果。预览无需作答。"));
    }

    private Session ensureChallenge(long group, long user, Session session) {
        if (session.image != null && session.challengeUntil > now()) return session;
        ArithmeticCaptcha captcha = newCaptcha();
        String answer = captcha.text();
        store.challenge(group, user, answer, captchaImage(captcha), now() + CHALLENGE_SECONDS);
        return store.find(group, user);
    }

    private ArithmeticCaptcha newCaptcha() {
        ArithmeticCaptcha captcha = new ArithmeticCaptcha(160, 56);
        captcha.setLen(3);
        return captcha;
    }

    private byte[] captchaImage(ArithmeticCaptcha captcha) {
        String encoded = captcha.toBase64();
        return Base64.getDecoder().decode(encoded.substring(encoded.indexOf(',') + 1));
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
        SendMessage notice = SendMessage.builder().chatId(Long.toString(group)).parseMode("HTML")
                .text(mention(user) + "，请完成入群验证。")
                .replyMarkup(link(group, user)).build();
        store.trackMessage(group, user, MessageKind.NOTICE, sender.execute(notice).getMessageId());
    }

    private void tell(AbsSender sender, long user, String text) throws TelegramApiException {
        sender.execute(SendMessage.builder().chatId(Long.toString(user)).text(text).build());
    }

    private SendPhoto photo(long chat, byte[] image, String caption) {
        SendPhoto photo = new SendPhoto();
        photo.setChatId(Long.toString(chat));
        photo.setPhoto(new InputFile(new ByteArrayInputStream(image), "captcha.png"));
        photo.setCaption(caption);
        return photo;
    }

    private InlineKeyboardMarkup link(long group, long user) {
        InlineKeyboardButton button = InlineKeyboardButton.builder().text("去私信验证")
                .url("https://t.me/" + BaseInfo.getBotName() + "?start=_intoGroupInfo" + group + "and" + user).build();
        return new InlineKeyboardMarkup(Collections.singletonList(Collections.singletonList(button)));
    }

    private String mention(long user) {
        return "<a href=\"tg://user?id=" + user + "\">新成员</a>";
    }

    private Object lock(long group, long user) {
        return locks[Math.floorMod(Objects.hash(group, user), locks.length)];
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }
}