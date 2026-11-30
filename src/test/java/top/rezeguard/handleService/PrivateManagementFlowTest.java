package top.rezeguard.handleService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.*;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;
import top.rezeguard.utils.ruleCacheMap.DeleteRuleCacheMap;
import top.rezeguard.callBack.CommonCallBack;
import java.lang.reflect.Field;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

class PrivateManagementFlowTest {
    private final BotHelper bot = new BotHelper();
    private final AddRuleCacheMap sessions = new AddRuleCacheMap();
    private final AbsSender sender = mock(AbsSender.class);
    private final GroupInfoService groups = mock(GroupInfoService.class);
    private final CommonCallBack actions = mock(CommonCallBack.class);

    @BeforeEach void setup() throws Exception {
        inject(bot, "addRuleCacheMap", sessions);
        inject(bot, "deleteRuleCacheMap", new DeleteRuleCacheMap());
        inject(bot, "groupInfoService", groups);
        inject(bot, "sendContent", new SendContent());
        inject(bot, "commonCallBack", actions);
        when(sender.execute(any(GetChatMember.class))).thenReturn(new ChatMemberOwner());
        GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();
        group.setGroupid("-1002"); group.setGroupname("B <&>"); group.setOwnerandanonymousadmins("42");
        when(groups.selAllByGroupId("-1002")).thenReturn(group);
        sessions.updateUserMapping("42", "-1001", "A", "notallow", "close", "close");
        sessions.setSettingsMessage(42, 7);
        when(sender.execute(any(SendMessage.class))).thenReturn(message(9));
    }

    @Test void switchingGroupsNeverReusesAnOldSettingsMessage() throws Exception {
        bot.handleCallbackQuery(sender, callback(7, "manageGroups:0"));
        bot.handleCallbackQuery(sender, callback(7, "openBoundGroup:-1002"));
        assertEquals(9, sessions.getSettingsMessage(42));
        bot.handleCallbackQuery(sender, callback(7, "cronOption"));
        verifyNoInteractions(actions);
        bot.handleCallbackQuery(sender, callback(9, "cronOption"));
        verify(actions).cronOption(eq(sender), any(Update.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void switchAttemptsOldKeyboardCleanupWithoutRestoringOldAuthorization(boolean cleanupFails) throws Exception {
        if (cleanupFails) doThrow(new TelegramApiException("offline cleanup failure")).when(sender)
                .execute(any(org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup.class));
        bot.handleCallbackQuery(sender, callback(7, "openBoundGroup:-1002"));
        java.util.List<org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup> edits =
                mockingDetails(sender).getInvocations().stream().map(i -> i.getArgument(0))
                .filter(org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup.class::isInstance)
                .map(org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup.class::cast)
                .collect(java.util.stream.Collectors.toList());
        assertEquals(1, edits.size());
        assertEquals("42", edits.get(0).getChatId());
        assertEquals(7, edits.get(0).getMessageId());
        assertTrue(edits.get(0).getReplyMarkup().getKeyboard().isEmpty());
        assertEquals(9, sessions.getSettingsMessage(42));
        assertEquals("-1002", sessions.getGroupIdForUser("42"));
        bot.handleCallbackQuery(sender, callback(7, "cronOption"));
        verifyNoInteractions(actions);
        bot.handleCallbackQuery(sender, callback(9, "cronOption"));
        verify(actions).cronOption(eq(sender), any(Update.class));
    }

    @Test void listSelectionIsConsumedAndLateNavigationCannotReplaceNewMenu() throws Exception {
        bot.handleCallbackQuery(sender, callback(7, "manageGroups:0"));
        bot.handleCallbackQuery(sender, callback(7, "openBoundGroup:-1002"));
        assertEquals(java.util.List.of(7), cleanedMessageIds());
        CommonCallBack handler = new CommonCallBack();
        inject(handler, "groupInfoService", groups);
        inject(handler, "addRuleCacheMap", sessions);
        inject(handler, "sendContent", new SendContent());
        inject(handler, "schedulerService", mock(top.rezeguard.scheduledTasks.SchedulerService.class));
        inject(handler, "handleOption", mock(top.rezeguard.scheduledTasks.HandleOption.class));
        inject(bot, "commonCallBack", handler);
        clearInvocations(sender, groups);
        bot.handleCallbackQuery(sender, callback(7, "manageGroups:0"));
        bot.handleCallbackQuery(sender, callback(7, "openBoundGroup:-1002"));
        verify(sender, never()).execute(any(EditMessageText.class));
        verify(sender, never()).execute(any(SendMessage.class));
        assertEquals(9, sessions.getSettingsMessage(42));
        bot.handleCallbackQuery(sender, callback(7, "cronOption"));
        verify(groups, never()).updateSelectiveByChatId(any(), anyString());
        bot.handleCallbackQuery(sender, callback(9, "cronOption"));
        verify(groups).updateSelectiveByChatId(any(), eq("-1002"));
    }


    private java.util.List<Integer> cleanedMessageIds() {
        return mockingDetails(sender).getInvocations().stream().map(call -> call.getArgument(0))
                .filter(org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup.class::isInstance)
                .map(org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup.class::cast)
                .peek(edit -> { assertEquals("42", edit.getChatId()); assertTrue(edit.getReplyMarkup().getKeyboard().isEmpty()); })
                .map(edit -> edit.getMessageId()).collect(java.util.stream.Collectors.toList());
    }

    @Test void failedListRenderStillInvalidatesSettings() throws Exception {
        doThrow(new TelegramApiException("offline")).when(sender).execute(any(EditMessageText.class));
        assertThrows(TelegramApiException.class, () -> bot.handleCallbackQuery(sender, callback(7, "manageGroups:0")));
        assertNull(sessions.getSettingsMessage(42));
        bot.handleCallbackQuery(sender, callback(7, "cronOption"));
        verifyNoInteractions(actions);
    }

    @Test void failedSwitchCannotLeaveOldMenuAuthorizedForNewGroup() throws Exception {
        doThrow(new TelegramApiException("offline render failure")).when(sender).execute(any(EditMessageText.class));
        doThrow(new TelegramApiException("offline render failure")).when(sender).execute(any(SendMessage.class));
        assertThrows(TelegramApiException.class, () -> bot.handleCallbackQuery(sender, callback(7, "openBoundGroup:-1002")));
        assertEquals(java.util.List.of(7), cleanedMessageIds());
        bot.handleCallbackQuery(sender, callback(7, "cronOption"));
        verifyNoInteractions(actions);
        assertNull(sessions.getSettingsMessage(42));
    }

    @Test void homeToVerificationAndBackKeepsEscapedGroupAndNavigation() throws Exception {
        HighDefenseVerification verification = mock(HighDefenseVerification.class);
        inject(bot, "highDefenseVerification", verification);
        top.rezeguard.callBack.groupSetting.SetGroupSettingView settings = new top.rezeguard.callBack.groupSetting.SetGroupSettingView();
        inject(settings, "addRuleCacheMap", sessions);
        inject(settings, "groupInfoService", groups);
        inject(settings, "sendContent", new SendContent());
        inject(bot, "setGroupSettingView", settings);
        bot.sendPrivateHome(sender, callback(6, "privateHome"));
        bot.handleCallbackQuery(sender, callback(6, "manageGroups:0"));
        bot.handleCallbackQuery(sender, callback(6, "openBoundGroup:-1002"));
        bot.handleCallbackQuery(sender, callback(9, "groupSetting"));
        bot.handleCallbackQuery(sender, callback(9, "changeGroupCheckStatus"));
        bot.handleCallbackQuery(sender, callback(9, "groupSetting"));
        bot.handleCallbackQuery(sender, callback(9, "backMainMenu"));
        java.util.List<EditMessageText> edits = mockingDetails(sender).getInvocations().stream()
                .map(i -> i.getArgument(0)).filter(EditMessageText.class::isInstance)
                .map(EditMessageText.class::cast).collect(java.util.stream.Collectors.toList());
        assertEquals(6, edits.size());
        for (EditMessageText edit : edits.subList(2, 6)) {
            assertTrue(edit.getText().contains("B &lt;&amp;&gt;"), edit.getText());
            assertTrue(edit.getText().contains("群组 ID：<code>-1002</code>"), edit.getText());
            assertFalse(edit.getText().contains("null"));
            assertEquals("html", edit.getParseMode().toLowerCase());
        }
        assertTrue(edits.get(2).getText().contains("已关闭"));
        assertTrue(edits.get(3).getReplyMarkup().getKeyboard().stream().flatMap(java.util.Collection::stream)
                .anyMatch(b -> "groupSetting".equals(b.getCallbackData())));
        assertEquals(9, sessions.getSettingsMessage(42));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"changeGroupWelcomeStatus", "changeIntoGroupUserNameCheckStatus"})
    void failedSettingSaveKeepsNavigationAndShowsFailure(String callback) throws Exception {
        top.rezeguard.callBack.groupSetting.SetGroupSettingView settings = new top.rezeguard.callBack.groupSetting.SetGroupSettingView();
        inject(settings, "addRuleCacheMap", sessions);
        inject(settings, "groupInfoService", groups);
        inject(settings, "sendContent", new SendContent());
        inject(bot, "setGroupSettingView", settings);
        bot.openBoundGroup(sender, callback(6, "openBoundGroup:-1002"), "-1002");
        bot.handleCallbackQuery(sender, callback(9, callback));
        EditMessageText edit = mockingDetails(sender).getInvocations().stream().map(i -> i.getArgument(0))
                .filter(EditMessageText.class::isInstance).map(EditMessageText.class::cast).findFirst().orElseThrow();
        assertTrue(edit.getText().contains("保存失败"));
        assertTrue(edit.getText().contains("B &lt;&amp;&gt;"));
        assertTrue(edit.getReplyMarkup().getKeyboard().stream().flatMap(java.util.Collection::stream)
                .anyMatch(b -> "enhancedProtection".equals(b.getCallbackData())));
    }

    @Test void workspaceAndSubpageKeepGroupIdentityAndEscapeRuleText() throws Exception {
        ModerationRules rules = mock(ModerationRules.class);
        when(rules.list("-1002")).thenReturn(java.util.List.of(new ModerationRules.Rule(1, "phrase", "<b>unsafe & text</b>")));
        ModerationConsole console = new ModerationConsole(mock(AntiRaidService.class), mock(ReportInbox.class), rules, new SendContent());
        inject(console, "sessions", sessions);
        inject(bot, "moderationConsole", console);
        bot.openBoundGroup(sender, callback(6, "openBoundGroup:-1002"), "-1002");
        bot.handleCallbackQuery(sender, callback(9, "mod:desk"));
        bot.handleCallbackQuery(sender, callback(9, "mod:ruleList"));
        bot.handleCallbackQuery(sender, callback(9, "mod:desk"));
        java.util.List<EditMessageText> edits = mockingDetails(sender).getInvocations().stream().map(i -> i.getArgument(0))
                .filter(EditMessageText.class::isInstance).map(EditMessageText.class::cast).collect(java.util.stream.Collectors.toList());
        assertEquals(3, edits.size());
        assertTrue(edits.get(1).getText().contains("&lt;b&gt;unsafe &amp; text&lt;/b&gt;"));
        for (EditMessageText edit : edits) {
            assertTrue(edit.getText().contains("B &lt;&amp;&gt;"));
            assertTrue(edit.getText().contains("群组 ID：<code>-1002</code>"));
        }
    }

    static Message message(int id) {
        Message m = new Message(); m.setMessageId(id); m.setChat(new Chat(42L, "private"));
        m.setFrom(new User(42L, "Admin", false)); return m;
    }
    static Update callback(int id, String data) {
        CallbackQuery q = new CallbackQuery(); q.setId("offline"); q.setData(data);
        q.setFrom(new User(42L, "Admin", false)); q.setMessage(message(id));
        Update u = new Update(); u.setCallbackQuery(q); return u;
    }
    static void inject(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }
}
