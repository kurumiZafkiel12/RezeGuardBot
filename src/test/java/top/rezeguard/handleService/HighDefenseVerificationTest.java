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
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberRestricted;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.sqlService.HighDefenseVerificationStore;
import top.rezeguard.sqlService.HighDefenseVerificationStore.Session;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HighDefenseVerificationTest {
    private static final long GROUP = -100123L;
    private static final long USER = 42L;
    private final HighDefenseVerificationStore store = mock(HighDefenseVerificationStore.class);
    private final TaskScheduler scheduler = mock(TaskScheduler.class);
    private final AbsSender sender = mock(AbsSender.class);
    private final GroupInfoService groupInfo = mock(GroupInfoService.class);
    private final HighDefenseVerification service = new HighDefenseVerification(
            store, groupInfo, mock(BotRecordService.class), scheduler);

    @Test
    void previewSendsOnlyAPrivateSampleWithoutCreatingAChallenge() throws Exception {
        service.preview(sender, USER);
        ArgumentCaptor<SendPhoto> sample = ArgumentCaptor.forClass(SendPhoto.class);
        verify(sender).execute(sample.capture());
        assertEquals(Long.toString(USER), sample.getValue().getChatId());
        assertTrue(sample.getValue().getCaption().contains("预览"));
        verifyNoInteractions(store);
    }

    @Test
    void acceptsPlainAnswerForOnePrivateChallenge() throws Exception {
        Session session = new Session();
        session.state = "pending";
        session.answer = "18";
        session.challengeUntil = Instant.now().getEpochSecond() + 100;
        GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();
        group.setIntogroupcheckflag("open");
        group.setCaptchamode(HighDefenseVerification.MODE);
        when(store.findPrivateChallenges(USER)).thenReturn(Collections.singletonList(GROUP));
        when(store.find(GROUP, USER)).thenReturn(session);
        when(groupInfo.selAllByGroupId(Long.toString(GROUP))).thenReturn(group);

        assertTrue(service.answer(sender, plainAnswer()));
        verify(store).complete(GROUP, USER);
        verify(sender).execute(any(SendMessage.class));
    }

    @Test
    void multiplePrivateChallengesAskForExplicitReply() throws Exception {
        when(store.findPrivateChallenges(USER)).thenReturn(Arrays.asList(GROUP, -100124L));
        assertTrue(service.answer(sender, plainAnswer()));
        verify(store, never()).complete(anyLong(), anyLong());
        verify(sender).execute(any(SendMessage.class));
    }

    private Message plainAnswer() {
        Message message = new Message();
        message.setFrom(new User(USER, "Member", false));
        message.setText("18");
        return message;
    }

    @Test
    void dualEventsDoNotRestartVerificationButARejoinDoes() {
        Session session = new Session();
        session.joinedAt = 100;
        session.state = "done";
        assertTrue(HighDefenseVerification.duplicateJoin(session, 101));
        assertFalse(HighDefenseVerification.duplicateJoin(session, 111));
        session.state = "left";
        assertTrue(HighDefenseVerification.duplicateJoin(session, 99));
        assertFalse(HighDefenseVerification.duplicateJoin(session, 101));
    }

    @Test
    void persistedReleaseRetriesAndCompletesOnlyAfterTelegramSuccess() throws Exception {
        Session session = new Session();
        session.state = "release";
        session.muteUntil = (int) (Instant.now().getEpochSecond() + 500);
        ChatMemberRestricted restricted = new ChatMemberRestricted();
        restricted.setUntilDate(session.muteUntil);
        when(store.due(anyLong())).thenReturn(Collections.singletonList(new long[]{GROUP, USER}));
        when(store.find(GROUP, USER)).thenReturn(session);
        when(sender.execute(any(GetChatMember.class))).thenReturn(restricted);
        when(sender.execute(any(RestrictChatMember.class))).thenReturn(false, true);

        service.startRetries(sender);
        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).scheduleWithFixedDelay(job.capture(), anyLong());
        job.getValue().run();
        verify(store).queueRelease(eq(GROUP), eq(USER), anyLong());
        verify(store, never()).complete(GROUP, USER);
        job.getValue().run();
        verify(store).complete(GROUP, USER);
        verify(sender).execute(any(SendMessage.class));
    }

    @Test
    void pendingMessageIsDeletedAndMuteIntentIsPersistedBeforeCallingTelegram() throws Exception {
        Session session = new Session();
        session.state = "pending";
        session.notice = 9;
        when(store.find(GROUP, USER)).thenReturn(session);
        ChatMember member = mock(ChatMember.class);
        when(member.getStatus()).thenReturn("member");
        when(sender.execute(any(GetChatMember.class))).thenReturn(member);
        when(sender.execute(any(RestrictChatMember.class))).thenReturn(true);
        Message message = new Message();
        message.setMessageId(8);
        message.setChat(new Chat(GROUP, "supergroup"));
        message.setFrom(new User(USER, "Member", false));

        assertTrue(service.intercept(sender, message));
        InOrder order = inOrder(sender, store);
        order.verify(sender).execute(new DeleteMessage(Long.toString(GROUP), 8));
        order.verify(store).setMute(eq(GROUP), eq(USER), anyInt());
        order.verify(sender).execute(any(RestrictChatMember.class));
        verify(sender, never()).execute(any(SendPhoto.class));
        verify(sender, never()).execute(any(SendMessage.class));
    }

    @Test
    void unrelatedAdminMuteDoesNotMatchVerificationMute() {
        ChatMemberRestricted restricted = new ChatMemberRestricted();
        restricted.setUntilDate(200);
        assertTrue(HighDefenseVerification.ownsMute(200, restricted));
        assertFalse(HighDefenseVerification.ownsMute(201, restricted));
    }
}