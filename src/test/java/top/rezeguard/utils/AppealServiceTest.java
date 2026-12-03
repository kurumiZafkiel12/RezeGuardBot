package top.rezeguard.utils;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.handleService.PunishmentReview;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AppealServiceTest {
    private final PunishmentReview reviews = mock(PunishmentReview.class);
    private final AbsSender sender = mock(AbsSender.class);
    private final AppealService service = new AppealService(reviews);

    @Test
    void privateAppealUsesTheAuthenticatedUserAndPreservesTheReason() throws Exception {
        when(reviews.appeal("-1001", 123, 42, "我的说明")).thenReturn(true);
        assertTrue(service.command(sender, message("/appeal -1001 #123 我的说明", 42)));
        verify(reviews).appeal("-1001", 123, 42, "我的说明");
        assertTrue(sentText().contains("申诉已提交"));
    }

    @Test
    void myCasesShowsOnlyMemberFacingMetadata() throws Exception {
        PunishmentReview.Case entry = new PunishmentReview.Case(55, "42", "ADMIN_MUTE",
                "内部理由", 7, "2026-12-04", "申诉详情", true, "correction", 99L, "2026-12-04", null, null, null);
        when(reviews.mine("-1001", 42)).thenReturn(List.of(entry));
        assertTrue(service.command(sender, message("/mycases -1001", 42)));
        String text = sentText();
        assertTrue(text.contains("#55"));
        assertTrue(text.contains("待纠正"));
        assertFalse(text.contains("内部理由"));
        assertFalse(text.contains("申诉详情"));
    }

    @Test
    void groupAppealNeverQueriesPrivateRecords() throws Exception {
        assertFalse(service.command(sender, message("/appeal -1001 1 理由", -1001)));
        verifyNoInteractions(reviews, sender);
    }

    @Test
    void anOverflowingCaseIdIsRejected() throws Exception {
        assertTrue(service.command(sender, message("/appeal -1001 9999999999999999999 理由", 42)));
        verifyNoInteractions(reviews);
        assertTrue(sentText().contains("无法提交"));
    }

    @Test
    void legacyButtonsNeverDecideOrReleaseAPunishment() throws Exception {
        CallbackQuery query = new CallbackQuery();
        query.setId("test");
        query.setFrom(new User(42L, "Member", false));
        query.setMessage(message("", -1001));
        query.setData("adminAppealYes_-1001_42");
        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        assertTrue(service.handleLegacy(sender, query, answer));
        assertTrue(answer.getText().contains("处罚复核"));
        query.setData("appealReq_-1001_43");
        assertTrue(service.handleLegacy(sender, query, answer));
        assertTrue(answer.getText().contains("无效"));
        verifyNoInteractions(reviews);
    }

    private String sentText() throws Exception {
        ArgumentCaptor<SendMessage> sent = ArgumentCaptor.forClass(SendMessage.class);
        verify(sender).execute(sent.capture());
        assertEquals("42", sent.getValue().getChatId());
        return sent.getValue().getText();
    }

    private Message message(String text, long chat) {
        Message message = new Message();
        message.setText(text);
        message.setFrom(new User(42L, "Member", false));
        message.setMessageId(7);
        message.setChat(new Chat(chat, chat > 0 ? "private" : "supergroup"));
        return message;
    }
}
