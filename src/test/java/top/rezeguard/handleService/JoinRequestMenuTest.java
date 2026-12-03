package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class JoinRequestMenuTest {
    private static final long GROUP = -1001234567890L;
    private static final long ACTOR = 9L;
    private static final long ID = JoinRequestInbox.revision(1765000000, 98);
    private final JoinRequestInbox inbox = mock(JoinRequestInbox.class);
    private final AbsSender sender = mock(AbsSender.class);
    private final JoinRequestMenu menu = new JoinRequestMenu(inbox);

    @Test
    void groupMessageAndFormerAdminCannotUseApprovalButtons() throws Exception {
        menu.handle(sender, callback(GROUP, "approve"));
        verifyNoInteractions(inbox);
        when(inbox.permissionIssue(sender, GROUP, ACTOR)).thenReturn("当前账号没有该群的邀请成员权限");
        menu.handle(sender, callback(ACTOR, "approve"));
        verify(inbox, never()).decide(sender, GROUP, ID, ACTOR, true);
        verify(sender, times(2)).execute(any(AnswerCallbackQuery.class));
        verify(sender, never()).execute(any(EditMessageText.class));
    }

    @Test
    void firstClickShowsConfirmationAndOnlyExplicitConfirmationActs() throws Exception {
        when(inbox.find(GROUP, ID)).thenReturn(item(ID, "pending"), item(ID, "approved"));
        menu.handle(sender, callback(ACTOR, "askApprove"));
        EditMessageText confirmation = mockingDetails(sender).getInvocations().stream()
                .map(call -> call.getArguments()[0]).filter(EditMessageText.class::isInstance)
                .map(EditMessageText.class::cast).findFirst().orElseThrow();
        assertTrue(confirmation.getText().contains("确认批准"));
        assertTrue(confirmation.getReplyMarkup().getKeyboard().get(0).get(0).getCallbackData().contains(":approve:"));
        verify(inbox, never()).decide(sender, GROUP, ID, ACTOR, true);

        when(inbox.decide(sender, GROUP, ID, ACTOR, true)).thenReturn("已批准");
        menu.handle(sender, callback(ACTOR, "approve"));
        verify(inbox).decide(sender, GROUP, ID, ACTOR, true);
    }

    @Test
    void listPageUsesBoundedTelegramCallbacksAndOffersPagination() throws Exception {
        List<JoinRequestInbox.Request> records = new ArrayList<>();
        for (int i = 0; i < 9; i++) records.add(item(ID - i, "pending"));
        when(inbox.list(GROUP, false, Long.MAX_VALUE)).thenReturn(records);
        menu.open(sender, ACTOR, GROUP);
        ArgumentCaptor<SendMessage> sent = ArgumentCaptor.forClass(SendMessage.class);
        verify(sender).execute(sent.capture());
        assertEquals(Long.toString(ACTOR), sent.getValue().getChatId());
        org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup keyboard =
                (org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup) sent.getValue().getReplyMarkup();
        assertEquals(10, keyboard.getKeyboard().size());
        assertEquals("下一页", keyboard.getKeyboard().get(8).get(0).getText());
        assertTrue(keyboard.getKeyboard().stream().flatMap(List::stream)
                .allMatch(button -> button.getCallbackData().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 64));
    }

    private static JoinRequestInbox.Request item(long id, String state) {
        return new JoinRequestInbox.Request(id, 42L, 1765000000L, "申请人", "测试入口", state, null, 0);
    }

    private static CallbackQuery callback(long chat, String action) {
        Message msg = new Message();
        msg.setChat(new Chat(chat, chat > 0 ? "private" : "supergroup"));
        msg.setMessageId(12);
        CallbackQuery callback = new CallbackQuery();
        callback.setId("callback");
        callback.setFrom(new User(ACTOR, "管理员", false));
        callback.setMessage(msg);
        callback.setData("joinq:" + GROUP + ":" + action + ":" + ID);
        return callback;
    }
}
