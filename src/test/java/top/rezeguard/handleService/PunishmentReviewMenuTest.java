package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.CopyMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.utils.CheckUser;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PunishmentReviewMenuTest {
    private final PunishmentReview reviews = mock(PunishmentReview.class);
    private final ReportInbox reports = mock(ReportInbox.class);
    private final CheckUser users = mock(CheckUser.class);
    private final AbsSender sender = mock(AbsSender.class);
    private final PunishmentReviewMenu menu = new PunishmentReviewMenu(reviews, reports, users);

    @Test
    void publicOrRevokedCallbackCannotReadOrDecide() throws Exception {
        menu.handle(sender, query("pr:-1001:case:7", -1001));
        verifyNoInteractions(users, reviews, reports);
        menu.handle(sender, query("pr:-1001:fixA:7", 9));
        verify(users).hasLivePermission(sender, "-1001", 9, CheckUser.Permission.RESTRICT_MEMBERS);
        verifyNoInteractions(reviews, reports);
    }

    @Test
    void detailLinksReportOnlyWithinTheCaseGroupAndDisplaysPlainText() throws Exception {
        allowed();
        when(reviews.find("-1001", 7)).thenReturn(entry());
        when(reports.linkedMessage(-1001, 5)).thenReturn(new ReportInbox.Report(123, 5, 42L, "deleted", 9L));
        when(reports.reasons(123)).thenReturn(List.of("<b>举报理由</b>"));
        menu.handle(sender, query("pr:-1001:case:7", 9));
        EditMessageText edit = (EditMessageText) mockingDetails(sender).getInvocations().stream()
                .map(invocation -> invocation.getArgument(0)).filter(EditMessageText.class::isInstance).findFirst().orElseThrow();
        assertTrue(edit.getText().contains("同一消息的举报 #123"));
        assertTrue(edit.getText().contains("<b>举报理由</b>"));
        assertNull(edit.getParseMode());
        assertTrue(edit.getReplyMarkup().getKeyboard().stream().flatMap(List::stream)
                .allMatch(button -> button.getCallbackData().getBytes(StandardCharsets.UTF_8).length <= 64));
    }

    @Test
    void callbackRecordsExpectedAppealStateAndNeverPerformsPunishment() throws Exception {
        allowed();
        when(reviews.find("-1001", 7)).thenReturn(entry());
        menu.handle(sender, query("pr:-1001:fix:7", 9));
        verify(reviews, never()).decide(anyString(), anyLong(), anyLong(), anyBoolean(), anyBoolean());
        menu.handle(sender, query("pr:-1001:fixA:7", 9));
        verify(reviews).decide("-1001", 7, 9, true, true);
        assertTrue(mockingDetails(sender).getInvocations().stream().map(invocation -> invocation.getArgument(0))
                .allMatch(operation -> operation instanceof EditMessageText || operation instanceof AnswerCallbackQuery));
    }

    @Test
    void evidenceUsesPrivateRecipientAndScopedOriginalMessage() throws Exception {
        allowed();
        when(reviews.find("-1001", 7)).thenReturn(entry());
        menu.handle(sender, query("pr:-1001:evidence:7", 9));
        verify(sender).execute(CopyMessage.builder().chatId("9").fromChatId("-1001").messageId(5).build());
    }

    @Test
    void correctionQueueRequiresLivePermissionAndUsesTheBoundGroup() throws Exception {
        allowed();
        menu.handle(sender, query("pr:-1001:correct", 9));
        verify(reviews).list("-1001", PunishmentReview.Queue.CORRECTIONS, Long.MAX_VALUE);
        verifyNoInteractions(reports);
    }

    @Test
    void correctionClosureRequiresConfirmationAndRecordsOnlyTheSelectedOutcome() throws Exception {
        allowed();
        PunishmentReview.Case pending = new PunishmentReview.Case(7L, "42", "ADMIN_MUTE", "理由", null,
                "2026-12-04", "反对", true, "correction", 12L, "2026-12-04", null, null, null);
        when(reviews.find("-1001", 7)).thenReturn(pending);
        menu.handle(sender, query("pr:-1001:skip:7", 9));
        verify(reviews, never()).closeCorrection(anyString(), anyLong(), anyLong(), anyBoolean());
        menu.handle(sender, query("pr:-1001:skipYes:7", 9));
        verify(reviews).closeCorrection("-1001", 7, 9, false);
        assertTrue(mockingDetails(sender).getInvocations().stream().map(invocation -> invocation.getArgument(0))
                .allMatch(operation -> operation instanceof EditMessageText || operation instanceof AnswerCallbackQuery));
    }

    private void allowed() {
        when(users.hasLivePermission(sender, "-1001", 9, CheckUser.Permission.RESTRICT_MEMBERS)).thenReturn(true);
    }

    private PunishmentReview.Case entry() {
        return new PunishmentReview.Case(7L, "42", "RULE_DELETE", "理由", 5,
                "2026-12-04", "反对", true, null, null, null, null, null, null);
    }

    private CallbackQuery query(String data, long chatId) {
        CallbackQuery query = new CallbackQuery();
        query.setId("test");
        query.setFrom(new User(9L, "Admin", false));
        Message message = new Message();
        message.setChat(new Chat(chatId, chatId > 0 ? "private" : "supergroup"));
        message.setMessageId(12);
        query.setMessage(message);
        query.setData(data);
        return query;
    }
}
