package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.objects.*;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.utils.*;
import top.rezeguard.utils.groupCaptch.*;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@ExtendWith(MockitoExtension.class)
class BotHelperPublicRoutingTest {
    @Mock AbsSender sender;
    @Mock AddRuleCacheMap settings;
    @Mock AppealService appeals;
    @Mock EmojiCaptchaService emoji;
    @Mock FollowChannelVerification channel;
    @Mock HighDefenseVerification highDefense;
    @Mock AntiRaidService raid;
    @Mock JoinRequestMenu joinRequests;
    @Spy CheckUser checkUser = new CheckUser();
    @Mock AdminAllow allow;
    @Mock CaptchaManagerCacheMap sessions;
    @Mock TimerDelete timer;
    @InjectMocks BotHelper bot;

    @Test
    void publicGroupModerationRoutesWithoutPrivateSettings() throws Exception {
        Update request = callback("appealReq_-1001_42", -1001);
        when(appeals.handleLegacy(eq(sender), eq(request.getCallbackQuery()), any())).thenReturn(true);
        bot.handleCallbackQuery(sender, request);
        verify(appeals).handleLegacy(eq(sender), eq(request.getCallbackQuery()), any());
        Update yes = callback("adminAppealYes_-1001_42", -1001);
        when(appeals.handleLegacy(eq(sender), eq(yes.getCallbackQuery()), any())).thenReturn(true);
        bot.handleCallbackQuery(sender, yes);
        verify(appeals).handleLegacy(eq(sender), eq(yes.getCallbackQuery()), any());
        Update no = callback("adminAppealNo_-1001_42", -1001);
        when(appeals.handleLegacy(eq(sender), eq(no.getCallbackQuery()), any())).thenReturn(true);
        bot.handleCallbackQuery(sender, no);
        verify(appeals).handleLegacy(eq(sender), eq(no.getCallbackQuery()), any());
        Update off = callback("raidOff_-1001", -1001);
        bot.handleCallbackQuery(sender, off);
        verify(raid).handleRaidOff(eq(sender), eq(off), any());
    }

    @Test
    void privateVerificationRoutesWithoutSettingsSession() throws Exception {
        Update click = callback("emojiCaptcha_42_0", 42);
        bot.handleCallbackQuery(sender, click);
        verify(emoji).handleEmojiClick(eq(sender), eq(click), any());
        Update follow = callback("answerReplyhandle", 42);
        bot.handleCallbackQuery(sender, follow);
        verify(channel).answerReplyhandle(sender, follow);
        Update high = callback(HighDefenseVerification.CALLBACK + "test", 42);
        bot.handleCallbackQuery(sender, high);
        verify(highDefense).callback(sender, high.getCallbackQuery());
    }

    @Test
    void groupAdminButtonsStillReachTheirAuthorizationAndActions() throws Exception {
        ChatMemberOwner owner = new ChatMemberOwner();
        owner.setUser(new User(42L, "Admin", false));
        when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember.class)))
                .thenReturn(owner);
        bot.handleCallbackQuery(sender, callback("adminUnrestrict42", -1001));
        verify(allow).allow(eq(sender), eq(42L), eq("-1001"), eq(0), any(), eq(true));
        bot.handleCallbackQuery(sender, callback("adminUnmute42", -1001));
        verify(allow).allow(eq(sender), eq(42L), eq("-1001"), eq(0), any(), eq(false));
        bot.handleCallbackQuery(sender, callback("adminUnBan42", -1001));
        verify(allow).allowUnBan(eq(sender), eq(42L), eq("-1001"), eq(0), any());
    }

    @Test
    void removedAdminCannotUseAnExistingGroupButton() throws Exception {
        when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember.class)))
                .thenReturn(new org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberMember());
        bot.handleCallbackQuery(sender, callback("adminUnmute42", -1001));
        verifyNoInteractions(allow);
    }

    @Test
    void intakeUpdatesAndPrivateApprovalButtonsReachTheJoinQueue() throws Exception {
        top.rezeguard.bot.CommonFunction pipeline = new top.rezeguard.bot.CommonFunction();
        JoinRequestInbox inbox = mock(JoinRequestInbox.class);
        java.lang.reflect.Field field = pipeline.getClass().getDeclaredField("joinRequestInbox");
        field.setAccessible(true);
        field.set(pipeline, inbox);
        Update joined = new Update();
        ChatJoinRequest request = new ChatJoinRequest();
        joined.setChatJoinRequest(request);
        joined.setUpdateId(17);
        pipeline.mainFunc(sender, joined);
        verify(inbox).record(request, 17);

        Update approval = callback("joinq:-1001:pending", 42);
        bot.handleCallbackQuery(sender, approval);
        verify(joinRequests).handle(sender, approval.getCallbackQuery());
    }

    @Test
    void botMembershipUpdateRegistersTheGroupWithoutASetupCommand() throws Exception {
        top.rezeguard.bot.CommonFunction pipeline = new top.rezeguard.bot.CommonFunction();
        org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor executor =
                mock(org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor.class);
        doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; }).when(executor).execute(any(Runnable.class));
        java.lang.reflect.Field pool = pipeline.getClass().getDeclaredField("threadPoolTaskExecutor");
        pool.setAccessible(true);
        pool.set(pipeline, executor);
        BotFirstIntoGroup registration = mock(BotFirstIntoGroup.class);
        java.lang.reflect.Field handler = pipeline.getClass().getDeclaredField("botFirstIntoGroup");
        handler.setAccessible(true);
        handler.set(pipeline, registration);
        Update update = new Update();
        org.telegram.telegrambots.meta.api.objects.ChatMemberUpdated membership =
                new org.telegram.telegrambots.meta.api.objects.ChatMemberUpdated();
        update.setMyChatMember(membership);

        pipeline.mainFunc(sender, update);

        verify(registration).handleMembership(sender, membership);
    }

    @Test
    void closeStillWorksWithoutSettings() throws Exception {
        Update close = callback("close", 42);
        bot.handleCallbackQuery(sender, close);
        verify(timer).closePrivateMenu(sender, close);
    }

    @Test
    void commonFunctionPipelineDeliversPrivateVerificationToRealBotHelper() throws Exception {
        top.rezeguard.bot.CommonFunction pipeline = new top.rezeguard.bot.CommonFunction();
        org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor executor = mock(org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor.class);
        doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; }).when(executor).execute(any(Runnable.class));
        java.lang.reflect.Field pool = pipeline.getClass().getDeclaredField("threadPoolTaskExecutor");
        pool.setAccessible(true);
        pool.set(pipeline, executor);
        java.lang.reflect.Field helper = pipeline.getClass().getDeclaredField("botHelper");
        helper.setAccessible(true);
        helper.set(pipeline, bot);
        Update click = callback("emojiCaptcha_42_0", 42);
        pipeline.mainFunc(sender, click);
        verify(emoji).handleEmojiClick(eq(sender), eq(click), any());
    }

    private Update callback(String data, long chatId) {
        Message message = new Message();
        message.setChat(new Chat(chatId, chatId > 0 ? "private" : "supergroup"));
        message.setMessageId(7);
        CallbackQuery query = new CallbackQuery();
        query.setFrom(new User(42L, "Admin", false));
        query.setId("test");
        query.setMessage(message);
        query.setData(data);
        Update update = new Update();
        update.setCallbackQuery(query);
        return update;
    }
}
