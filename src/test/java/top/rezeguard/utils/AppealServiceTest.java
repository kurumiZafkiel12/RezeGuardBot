package top.rezeguard.utils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.objects.*;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AppealServiceTest {
    @Mock AdminList admins;
    @Mock BotRecordService records;
    @Mock RestrictOrUnrestrictUser restrictions;
    @Mock AuditLogService audit;
    @Mock TimerDelete timer;
    @Mock AbsSender sender;
    @InjectMocks AppealService service;

    @Test
    void failedReleaseDoesNotClearCountersOrClaimApproval() throws Exception {
        ChatMemberOwner owner = new ChatMemberOwner();
        owner.setUser(new User(9L, "Owner", false));
        when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember.class))).thenReturn(owner);
        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        service.handleAppealYes(sender, callback("adminAppealYes_-1001_42", -1001), answer);
        verify(restrictions).unrestrictUser(sender, 42L, "-1001");
        verifyNoInteractions(records, audit);
        assertTrue(answer.getText().contains("重试"));
    }

    @Test
    void appealCannotTargetADifferentGroup() throws Exception {
        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        service.handleAppealYes(sender, callback("adminAppealYes_-1002_42", -1001), answer);
        verifyNoInteractions(admins, restrictions, records, audit);
        assertTrue(answer.getText().contains("无效"));
    }

    @Test
    void permissionLookupFailureIsClosedAndRetryable() throws Exception {
        lenient().when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember.class)))
                .thenThrow(new org.telegram.telegrambots.meta.exceptions.TelegramApiException("offline failure"));
        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        service.handleAppealYes(sender, callback("adminAppealYes_-1001_42", -1001), answer);
        verifyNoInteractions(restrictions, records, audit);
        assertTrue(answer.getText().contains("重试"));
    }

    @Test
    void dbResetFailureAfterUnrestrictDoesNotClaimCountersCleared() throws Exception {
        ChatMemberOwner owner = new ChatMemberOwner();
        owner.setUser(new User(9L, "Owner", false));
        when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember.class))).thenReturn(owner);
        when(restrictions.unrestrictUser(sender, 42L, "-1001")).thenReturn(true);
        when(records.updateRecordByGidAndUid(eq("-1001"), eq("42"), any())).thenReturn(false);

        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        service.handleAppealYes(sender, callback("adminAppealYes_-1001_42", -1001), answer);

        verify(audit).record(eq("-1001"), eq("42"), eq("APPEAL_APPROVED_DB_FAILED"), anyString(), isNull(), isNull());
        verify(sender, never()).execute(any(org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText.class));
        assertTrue(answer.getText().contains("清零失败"));
    }

    @Test
    void appealRequestEscapesHtmlInUserNames() throws Exception {
        Message message = new Message();
        message.setChat(new Chat(-1001L, "supergroup"));
        message.setMessageId(7);
        User user = new User(42L, "<script>bad&name</script>", false);
        user.setUserName("a<b>c");
        CallbackQuery query = new CallbackQuery();
        query.setId("req");
        query.setFrom(user);
        query.setMessage(message);
        query.setData("appealReq_-1001_42");
        Update update = new Update();
        update.setCallbackQuery(query);

        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        service.handleAppealReq(sender, update, answer);

        org.mockito.ArgumentCaptor<org.telegram.telegrambots.meta.api.methods.send.SendMessage> captor =
                org.mockito.ArgumentCaptor.forClass(org.telegram.telegrambots.meta.api.methods.send.SendMessage.class);
        verify(timer).sendTimedMessage(eq(sender), captor.capture(), anyInt());
        String html = captor.getValue().getText();
        assertTrue(html.contains("&lt;script&gt;bad&amp;name&lt;/script&gt;"));
        assertTrue(html.contains("a&lt;b&gt;c"));
        assertFalse(html.contains("<script>"));
    }

    private Update callback(String data, long group) {
        Message message = new Message();
        message.setChat(new Chat(group, "supergroup"));
        message.setMessageId(7);
        CallbackQuery query = new CallbackQuery();
        query.setId("test");
        query.setFrom(new User(9L, "Owner", false));
        query.setMessage(message);
        query.setData(data);
        Update update = new Update();
        update.setCallbackQuery(query);
        return update;
    }
}
