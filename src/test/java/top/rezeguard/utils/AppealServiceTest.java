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
