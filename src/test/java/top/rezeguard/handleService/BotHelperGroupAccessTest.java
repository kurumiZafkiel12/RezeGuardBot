package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.entity.AuditLog;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;

import java.util.List;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import top.rezeguard.entity.GroupInfo;
import top.rezeguard.utils.SendContent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BotHelperGroupAccessTest {
    @Mock private top.rezeguard.callBack.CommonCallBack commonCallBack;
    @Mock private AuditLogService auditLogs;
    @Mock private ModerationConsole moderationConsole;
    @Mock private AddRuleCacheMap sessions;
    @Mock private SendContent content;
    @Mock private AbsSender sender;
    @InjectMocks private BotHelper bot;

    @Test
    void ordinarySettingsCannotRunFromGroupChat() throws Exception {
        Update update = auditCallback(-1001L, "supergroup");
        update.getCallbackQuery().setData("cronOption");
        bot.handleCallbackQuery(sender, update);
        verifyNoInteractions(commonCallBack);
    }

    @Test
    void ordinarySettingsRequireAnActiveMessage() throws Exception {
        Update update = auditCallback(42L, "private");
        update.getCallbackQuery().setData("cronOption");
        bot.handleCallbackQuery(sender, update);
        verifyNoInteractions(commonCallBack);
    }

    @Test
    void stalePrivateSettingsCannotUseAnotherGroupContext() throws Exception {
        when(sessions.getSettingsMessage(42L)).thenReturn(8);
        when(sessions.getGroupIdForUser("42")).thenReturn("-1002");
        Update update = auditCallback(42L, "private");
        update.getCallbackQuery().setData("cronOption");
        bot.handleCallbackQuery(sender, update);
        verifyNoInteractions(commonCallBack);
    }

    @Test
    void currentPrivateSettingsStillDispatchAfterLivePermissionCheck() throws Exception {
        when(sessions.getSettingsMessage(42L)).thenReturn(7);
        when(sessions.getGroupIdForUser("42")).thenReturn("-1001");
        when(sender.execute(any(GetChatMember.class))).thenReturn(new ChatMemberOwner());
        Update update = auditCallback(42L, "private");
        update.getCallbackQuery().setData("cronOption");
        bot.handleCallbackQuery(sender, update);
        verify(commonCallBack).cronOption(sender, update);
    }

    @Test
    void moderationWorkspaceDoesNotRunGroupCallbacks() throws Exception {
        Update update = auditCallback(-1001L, "supergroup");
        update.getCallbackQuery().setData("mod:deleteYes:7");
        bot.handleCallbackQuery(sender, update);
        verifyNoInteractions(moderationConsole);
    }

    @Test
    void auditHistoryIsUnavailableFromGroupChat() throws Exception {
        bot.handleCallbackQuery(sender, auditCallback(-1001L, "supergroup"));
        verifyNoInteractions(auditLogs);
    }

    @Test
    void auditHistoryQueriesActivePrivateGroupAndDoesNotRenderModelOutput() throws Exception {
        when(sessions.getSettingsMessage(42L)).thenReturn(7);
        when(sessions.getGroupIdForUser("42")).thenReturn("-1001");
        when(sender.execute(any(GetChatMember.class))).thenReturn(new ChatMemberOwner());
        List<String> actions = List.of("APPEAL_SUBMITTED", "APPEAL_APPROVED", "APPEAL_REJECTED");
        AuditLog entry = new AuditLog();
        entry.setAction("APPEAL_APPROVED");
        entry.setCreatetime("2026-11-29 12:00:00");
        entry.setModelReply("provider-output");
        entry.setReason("raw-reason");
        when(auditLogs.latestByGroup("-1001", actions)).thenReturn(List.of(entry));
        when(content.editResponseMessage(any(), any(), eq("def"))).thenAnswer(call -> {
            top.rezeguard.entity.KeywordsFormat view = call.getArgument(1);
            assertTrue(view.getReplyText().contains("申诉通过"));
            assertFalse(view.getReplyText().contains("raw-reason"));
            assertFalse(view.getReplyText().contains("provider-output"));
            return new EditMessageText();
        });

        bot.handleCallbackQuery(sender, auditCallback(42L, "private"));

        verify(auditLogs).latestByGroup("-1001", actions);
        verify(sender).execute(any(EditMessageText.class));
    }

    private Update auditCallback(long chatId, String type) {
        Message message = new Message();
        message.setMessageId(7);
        message.setChat(new Chat(chatId, type));
        CallbackQuery callback = new CallbackQuery();
        callback.setId("test");
        callback.setFrom(new User(42L, "Admin", false));
        callback.setMessage(message);
        callback.setData("auditHistoryAppeal");
        Update update = new Update();
        update.setCallbackQuery(callback);
        return update;
    }

    @Test
    void permissionLinkRequestsOnlyTheMissingGroupRights() {
        assertEquals("https://t.me/RezeGuardBot?startgroup=start&admin=delete_messages+restrict_members",
                SendContent.permissionSetupUrl("RezeGuardBot", true, true));
        assertEquals("https://t.me/RezeGuardBot?startgroup=start&admin=restrict_members",
                SendContent.permissionSetupUrl("RezeGuardBot", false, true));
    }

    @Test
    void identifiesOnlyExactBoundUserIds() {
        GroupInfo group = new GroupInfo();
        assertFalse(BotHelper.isBound(group, 12L));
        group.setOwnerandanonymousadmins("112|34|56");
        assertFalse(BotHelper.isBound(group, 12L));
        assertTrue(BotHelper.isBound(group, 112L));
        assertTrue(BotHelper.isBound(group, 34L));
        assertTrue(BotHelper.isBound(group, 56L));
    }

    @Test
    void permitsOwnersAndAnonymousAdministratorsOnly() {
        ChatMemberAdministrator admin = mock(ChatMemberAdministrator.class);
        when(admin.getIsAnonymous()).thenReturn(false, true);
        assertTrue(BotHelper.canManage(mock(ChatMemberOwner.class)));
        assertFalse(BotHelper.canManage(admin));
        assertTrue(BotHelper.canManage(admin));
        assertFalse(BotHelper.canManage(null));
    }
}
