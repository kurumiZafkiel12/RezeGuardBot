package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.scheduling.TaskScheduler;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageCaption;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberRestricted;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.sqlService.HighDefenseVerificationStore;
import top.rezeguard.sqlService.HighDefenseVerificationStore.Session;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HighDefenseVerificationTest {
    private static final long GROUP = -100123L;
    private static final long USER = 42L;
    private final HighDefenseVerificationStore store = mock(HighDefenseVerificationStore.class);
    private final TaskScheduler scheduler = mock(TaskScheduler.class);
    private final AbsSender sender = mock(AbsSender.class);
    private final GroupInfoService groups = mock(GroupInfoService.class);
    private final BotRecordService records = mock(BotRecordService.class);
    private final HighDefenseVerification service = new HighDefenseVerification(store, groups, records, scheduler);

    @Test
    void previewShowsTheSameKeypadWithoutWritingARealSession() throws Exception {
        when(sender.execute(any(SendPhoto.class))).thenReturn(message(USER, "private", 7));
        service.preview(sender, USER);

        ArgumentCaptor<SendPhoto> sample = ArgumentCaptor.forClass(SendPhoto.class);
        verify(sender).execute(sample.capture());
        assertEquals(Long.toString(USER), sample.getValue().getChatId());
        assertTrue(sample.getValue().getCaption().contains("预览"));
        assertEquals("verify:0:0:1",
                ((InlineKeyboardMarkup) sample.getValue().getReplyMarkup()).getKeyboard().get(0).get(0).getCallbackData());
        service.callback(sender, tap(USER, 7, "verify:0:0:1"));
        assertTrue(editedCaption().getCaption().contains("1___"));
        verifyNoInteractions(store, records);
    }

    @Test
    void joinedPersistsTemporaryMuteAndSendsExactlyOneGroupEntry() throws Exception {
        enableGroup();
        ChatMember member = mock(ChatMember.class);
        when(member.getStatus()).thenReturn("member");
        when(sender.execute(any(GetChatMember.class))).thenReturn(member);
        when(sender.execute(any(RestrictChatMember.class))).thenReturn(true);
        when(store.setMute(eq(GROUP), eq(USER), anyInt())).thenReturn(true);
        when(sender.execute(any(SendMessage.class))).thenReturn(message(GROUP, "supergroup", 9));
        service.joined(sender, GROUP, USER, 100);

        InOrder order = inOrder(sender, store);
        order.verify(store).begin(GROUP, USER, 100);
        order.verify(store).setMute(eq(GROUP), eq(USER), anyInt());
        order.verify(sender).execute(any(RestrictChatMember.class));
        order.verify(sender).execute(any(SendMessage.class));
        order.verify(store).trackNotice(GROUP, USER, 9);
        verify(sender, never()).execute(any(SendPhoto.class));

        Session session = session("pending");
        session.joinedAt = 100;
        session.notice = 9;
        when(store.find(GROUP, USER)).thenReturn(session);
        service.joined(sender, GROUP, USER, 101);
        verify(sender, times(1)).execute(any(SendMessage.class));
    }

    @Test
    void oldArithmeticChallengeIsReplacedWithoutResettingMembership() throws Exception {
        enableGroup();
        Session old = session("pending");
        old.answer = "18";
        when(store.find(GROUP, USER)).thenReturn(old);
        when(sender.execute(any(SendPhoto.class))).thenReturn(message(USER, "private", 8));

        service.open(sender, GROUP, USER);

        verify(store).challenge(eq(GROUP), eq(USER), matches("[0-9]{4}:0:"), any(byte[].class), anyLong());
        verify(store).trackPrivate(GROUP, USER, 8);
        verify(store, never()).begin(anyLong(), anyLong(), anyLong());
    }

    @Test
    void keypadUsesCurrentPrivateMessageAndRevisionOnly() throws Exception {
        enableGroup();
        when(store.find(GROUP, USER)).thenReturn(session("pending"));
        when(store.updateProgress(eq(GROUP), eq(USER), eq(7), eq("1234:1:1"), eq(0))).thenReturn(true);
        String prefix = "verify:" + GROUP + ":";
        service.callback(sender, tap(USER, 6, prefix + "0:1"));
        service.callback(sender, tap(USER, 7, prefix + "2:1"));
        service.callback(sender, tap(USER, 7, prefix + "0:1"));
        verify(store, times(1)).updateProgress(GROUP, USER, 7, "1234:1:1", 0);
        verify(sender, times(1)).execute(any(EditMessageCaption.class));
    }

    @Test
    void correctFourthDigitCompletesAndRemovesTheGroupEntry() throws Exception {
        enableGroup();
        Session session = session("pending");
        session.answer = "1234:3:123";
        session.notice = 9;
        when(store.find(GROUP, USER)).thenReturn(session);
        when(store.queueRelease(eq(GROUP), eq(USER), anyLong())).thenReturn(true);

        service.callback(sender, tap(USER, 7, "verify:" + GROUP + ":3:4"));

        InOrder order = inOrder(store, records, sender);
        order.verify(store).queueRelease(eq(GROUP), eq(USER), anyLong());
        order.verify(records).addUserRecord(eq(Long.toString(GROUP)), eq(Long.toString(USER)), anyString());
        order.verify(store).complete(GROUP, USER);
        order.verify(sender).execute(new DeleteMessage(Long.toString(GROUP), 9));
        order.verify(sender).execute(any(EditMessageCaption.class));
        assertTrue(editedCaption().getCaption().contains("测试"));
    }

    @Test
    void wrongFourthDigitLocksTheRoundAfterThreeAttempts() throws Exception {
        enableGroup();
        Session session = session("pending");
        session.answer = "1234:3:123";
        session.attempts = 2;
        when(store.find(GROUP, USER)).thenReturn(session);
        when(store.updateProgress(GROUP, USER, 7, "1234:4:", 3)).thenReturn(true);

        service.callback(sender, tap(USER, 7, "verify:" + GROUP + ":3:9"));

        verify(store, never()).queueRelease(anyLong(), anyLong(), anyLong());
        assertEquals("verify:" + GROUP + ":4:r", editedCaption().getReplyMarkup().getKeyboard()
                .get(0).get(0).getCallbackData());
    }

    @Test
    void expiredKeyboardOpensANewChallengeAndRetiresOldMessage() throws Exception {
        enableGroup();
        Session session = session("pending");
        session.challengeUntil = 0;
        when(store.find(GROUP, USER)).thenReturn(session);
        when(sender.execute(any(SendPhoto.class))).thenReturn(message(USER, "private", 8));

        service.callback(sender, tap(USER, 7, "verify:" + GROUP + ":0:1"));

        verify(store).trackPrivate(GROUP, USER, 8);
        verify(sender).execute(new DeleteMessage(Long.toString(USER), 7));
        verify(store, never()).updateProgress(anyLong(), anyLong(), anyInt(), anyString(), anyInt());
    }

    @Test
    void groupKeyboardCannotBeUsedAsPrivateProof() throws Exception {
        CallbackQuery click = tap(USER, 7, "verify:" + GROUP + ":0:1");
        click.setMessage(message(GROUP, "supergroup", 7));

        service.callback(sender, click);

        verifyNoInteractions(store, records);
    }

    @Test
    void dualEventsDoNotRestartVerificationButARejoinDoes() {
        Session session = session("done");
        session.joinedAt = 100;
        assertTrue(HighDefenseVerification.duplicateJoin(session, 101));
        assertFalse(HighDefenseVerification.duplicateJoin(session, 111));
        session.state = "left";
        assertTrue(HighDefenseVerification.duplicateJoin(session, 99));
        assertFalse(HighDefenseVerification.duplicateJoin(session, 101));
    }

    @Test
    void persistedReleaseRetriesAndCompletesOnlyAfterTelegramSuccess() throws Exception {
        Session session = session("release");
        session.muteUntil = (int) (Instant.now().getEpochSecond() + 500);
        ChatMemberRestricted restricted = new ChatMemberRestricted();
        restricted.setUntilDate(session.muteUntil);
        when(store.due(anyLong())).thenReturn(List.of(new long[]{GROUP, USER}));
        when(store.find(GROUP, USER)).thenReturn(session);
        when(sender.execute(any(GetChatMember.class))).thenReturn(restricted);
        when(sender.execute(any(RestrictChatMember.class))).thenReturn(false, true);

        service.startRetries(sender);
        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).scheduleWithFixedDelay(job.capture(), anyLong());
        job.getValue().run();
        verify(store).deferRelease(eq(GROUP), eq(USER), anyLong());
        verify(store, never()).complete(GROUP, USER);
        job.getValue().run();
        verify(store).complete(GROUP, USER);
        verify(sender).execute(any(EditMessageCaption.class));
    }

    @Test
    void cancellationDoesNotLiftAnUnrelatedAdminMuteOrRecordAPass() throws Exception {
        Session session = session("cancel");
        session.muteUntil = (int) (Instant.now().getEpochSecond() + 500);
        ChatMemberRestricted restricted = new ChatMemberRestricted();
        restricted.setUntilDate(session.muteUntil + 300);
        when(store.due(anyLong())).thenReturn(List.of(new long[]{GROUP, USER}));
        when(store.find(GROUP, USER)).thenReturn(session);
        when(sender.execute(any(GetChatMember.class))).thenReturn(restricted);

        service.startRetries(sender);
        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).scheduleWithFixedDelay(job.capture(), anyLong());
        job.getValue().run();
        verify(store).complete(GROUP, USER);
        verify(sender, never()).execute(any(RestrictChatMember.class));
        verifyNoInteractions(records);
    }

    @Test
    void pendingMessageIsDeletedIfTemporaryRestrictionExpires() throws Exception {
        Session session = session("pending");
        session.notice = 9;
        when(store.find(GROUP, USER)).thenReturn(session);
        ChatMember member = mock(ChatMember.class);
        when(member.getStatus()).thenReturn("member");
        when(sender.execute(any(GetChatMember.class))).thenReturn(member);
        when(sender.execute(any(RestrictChatMember.class))).thenReturn(true);
        when(store.setMute(eq(GROUP), eq(USER), anyInt())).thenReturn(true);
        Message message = message(GROUP, "supergroup", 8);
        message.setFrom(new User(USER, "Member", false));

        assertTrue(service.intercept(sender, message));
        verify(store).setMute(eq(GROUP), eq(USER), anyInt());
        verify(sender).execute(new DeleteMessage(Long.toString(GROUP), 8));
        verify(sender, never()).execute(any(SendPhoto.class));
        verify(sender, never()).execute(any(SendMessage.class));
    }

    private EditMessageCaption editedCaption() {
        return mockingDetails(sender).getInvocations().stream()
                .map(invocation -> invocation.getArgument(0))
                .filter(EditMessageCaption.class::isInstance)
                .map(EditMessageCaption.class::cast)
                .findFirst().orElseThrow();
    }

    private void enableGroup() {
        GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();
        group.setGroupname("测试");
        group.setIntogroupcheckflag("open");
        group.setCaptchamode(HighDefenseVerification.MODE);
        when(groups.selAllByGroupId(Long.toString(GROUP))).thenReturn(group);
    }

    private Session session(String state) {
        Session session = new Session();
        session.state = state;
        session.image = new byte[]{1};
        session.answer = "1234:0:";
        session.privateMessage = 7;
        session.challengeUntil = Instant.now().getEpochSecond() + 100;
        return session;
    }

    private CallbackQuery tap(long user, int messageId, String data) {
        CallbackQuery callback = new CallbackQuery();
        callback.setId("tap");
        callback.setMessage(message(user, "private", messageId));
        callback.setFrom(new User(user, "Member", false));
        callback.setData(data);
        return callback;
    }

    private Message message(long chatId, String type, int id) {
        Message message = new Message();
        message.setMessageId(id);
        message.setChat(new Chat(chatId, type));
        return message;
    }
}
