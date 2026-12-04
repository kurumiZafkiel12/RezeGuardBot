package top.rezeguard.handleService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.callBack.spamOption.*;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.ruleCacheMap.*;
import static top.rezeguard.handleService.PrivateManagementFlowTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PrivateManagementBatch3Test {
    final BotHelper bot = new BotHelper();
    final AddRuleCacheMap sessions = new AddRuleCacheMap();
    final DeleteRuleCacheMap deletes = new DeleteRuleCacheMap();
    final AbsSender sender = mock(AbsSender.class);
    final GroupInfoService groups = mock(GroupInfoService.class);
    final GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();

    @BeforeEach void setup() throws Exception {
        sessions.updateUserMapping("42", "-1002", "B <&>", "notallow", "close", "close");
        deletes.updateUserMapping("42", "-1002", "B <&>", "notdelete");
        sessions.setSettingsMessage(42, 9);
        group.setGroupid("-1002"); group.setGroupname("B <&>"); group.setOwnerandanonymousadmins("42");
        group.setAntifloodflag("close"); group.setAntifloodsetting("5,10"); group.setCrontabflag("close");
        when(groups.selAllByGroupId("-1002")).thenReturn(group);
        when(sender.execute(any(GetChatMember.class))).thenReturn(new ChatMemberOwner());
        inject(bot, "addRuleCacheMap", sessions); inject(bot, "deleteRuleCacheMap", deletes);
        inject(bot, "groupInfoService", groups); inject(bot, "sendContent", new SendContent());
        wire("antiFlood", new AntiFlood()); wire("setFloodTime", new SetFloodTime()); wire("setFloodInfoCount", new SetFloodInfoCount());
    }
    void wire(String name, Object handler) throws Exception {
        inject(handler, "addRuleCacheMap", sessions); inject(handler, "groupInfoService", groups);
        inject(handler, "sendContent", new SendContent()); inject(bot, name, handler);
    }
    EditMessageText lastEdit() {
        return mockingDetails(sender).getInvocations().stream().map(i -> i.getArgument(0))
                .filter(EditMessageText.class::isInstance).map(EditMessageText.class::cast).reduce((a,b) -> b).orElseThrow();
    }
    void page(String data) throws Exception { bot.handleCallbackQuery(sender, callback(9, data)); }
    void identity() {
        assertTrue(lastEdit().getText().contains("B &lt;&amp;&gt;"), lastEdit().getText());
        assertTrue(lastEdit().getText().contains("群组 ID：<code>-1002</code>"));
        assertFalse(lastEdit().getText().contains("null"));
    }
    @ParameterizedTest @ValueSource(strings={"", "5", "5,", "bad,10"})
    void malformedStoredFloodSettingDoesNotCrashOrWrite(String setting) throws Exception {
        group.setAntifloodsetting(setting);
        page("floodTime12"); identity();
        verify(groups, never()).updateSelectiveByChatId(any(), anyString());
        assertTrue(lastEdit().getText().contains("配置无效"));
    }

    @ParameterizedTest @ValueSource(strings={"5", "5,", "0,10", "5,0", "bad,10", "1,5", "21,5", "5,21", "999999999,5"})
    void openingInvalidFloodConfigNeverWrites(String setting) throws Exception {
        group.setAntifloodsetting(setting);
        page("openAntiFloodFlag");
        verify(groups, never()).updateSelectiveByChatId(any(), anyString());
        assertTrue(lastEdit().getText().contains("配置无效"));
    }

    @ParameterizedTest @ValueSource(strings={"5", "5,"})
    void closingInvalidFloodConfigIsStillAllowed(String setting) throws Exception {
        group.setAntifloodsetting(setting); group.setAntifloodflag("open");
        page("closeAntiFloodFlag");
        verify(groups).updateSelectiveByChatId(argThat(g -> "close".equals(g.getAntifloodflag())), eq("-1002"));
    }

    @ParameterizedTest @ValueSource(strings={"x===del=x=2", "x===del=x=2、y=", "x===welcome=oops", "x===welcome=2147483648", "x===crontab=onlysendmessage、hello、2", "x===reply&&crontab=broken&&welcome=2", "x===btns=no-target", "x===btns=##action", "x===video=relative", "x===photo=relative"})
    void malformedActionsIncludingFirstSegmentNeverReachDatabase(String rule) throws Exception {
        top.rezeguard.callBack.replyRuleCallBack.AddAutoReplyRule add = new top.rezeguard.callBack.replyRuleCallBack.AddAutoReplyRule();
        inject(add, "addRuleCacheMap", sessions); inject(add, "groupInfoService", groups);
        inject(add, "sendContent", new SendContent()); inject(add, "replyLegal", new top.rezeguard.utils.ReplyLegal());
        sessions.updateUserMapping("42", "-1002", "B", "allow", "close", "close");
        group.setSettingtimestamp(Long.toString(System.currentTimeMillis()));
        org.telegram.telegrambots.meta.api.objects.Update input = new org.telegram.telegrambots.meta.api.objects.Update();
        input.setMessage(message(10)); input.getMessage().setText(rule);
        when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.send.SendMessage.class))).thenReturn(message(11));
        add.addNewRule(sender, input);
        verify(groups, never()).updateSelectiveByChatId(any(), anyString());
        assertFalse(new top.rezeguard.utils.ReplyLegal().validateRule(rule));
    }

    @org.junit.jupiter.api.Test void validFirstSegmentActionsAndOrdinaryTextKeepCompatibility() {
        for (String rule : java.util.List.of("x===del=x=2、y=3", "x===welcome=0", "x===welcome to the group", "x===del is text", "x===reply=hello", "x===photo=https://example.org/a", "x===btns=A##action", "x===0 0 12 * * ?&&crontab=OnlySendMessage、hello、0")) {
            assertTrue(new top.rezeguard.utils.ReplyLegal().validateRule(rule), rule);
            assertDoesNotThrow(() -> new top.rezeguard.entity.KeywordsFormat("id | " + rule));
        }
    }

    @org.junit.jupiter.api.Test void failedRuleSaveReportsFailureWithoutPreview() throws Exception {
        top.rezeguard.callBack.replyRuleCallBack.AddAutoReplyRule add = new top.rezeguard.callBack.replyRuleCallBack.AddAutoReplyRule();
        inject(add, "addRuleCacheMap", sessions); inject(add, "groupInfoService", groups);
        inject(add, "sendContent", new SendContent()); inject(add, "replyLegal", new top.rezeguard.utils.ReplyLegal());
        sessions.updateUserMapping("42", "-1002", "B <&>", "allow", "close", "close");
        group.setSettingtimestamp(Long.toString(System.currentTimeMillis()));
        org.telegram.telegrambots.meta.api.objects.Update input = new org.telegram.telegrambots.meta.api.objects.Update();
        input.setMessage(message(10)); input.getMessage().setText("x===reply");
        org.telegram.telegrambots.meta.api.objects.Message response = message(11);
        when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.send.SendMessage.class))).thenReturn(response);
        add.addNewRule(sender, input);
        org.mockito.ArgumentCaptor<org.telegram.telegrambots.meta.api.methods.send.SendMessage> sent = org.mockito.ArgumentCaptor.forClass(org.telegram.telegrambots.meta.api.methods.send.SendMessage.class);
        verify(sender).execute(sent.capture());
        assertTrue(sent.getValue().getText().contains("保存失败"));
        assertTrue(sent.getValue().getText().contains("B &lt;&amp;&gt;"));
        assertEquals(11, sessions.getSettingsMessage(42));
    }

    @org.junit.jupiter.api.Test void ruleAddBackDeleteBackUsesRealMenusAndStopsInput() throws Exception {
        top.rezeguard.callBack.replyRuleCallBack.SetAutoReplyMenu menu = new top.rezeguard.callBack.replyRuleCallBack.SetAutoReplyMenu();
        inject(menu, "addRuleCacheMap", sessions); inject(menu, "sendContent", new SendContent());
        inject(bot, "setAutoReplyMenu", menu);
        top.rezeguard.callBack.deleteRuleCallBack.SetDeleteView delete = new top.rezeguard.callBack.deleteRuleCallBack.SetDeleteView();
        inject(delete, "addRuleCacheMap", sessions); inject(delete, "deleteRuleCacheMap", deletes);
        inject(delete, "sendContent", new SendContent()); inject(bot, "setDeleteView", delete);
        for (String action : java.util.List.of("autoReply", "addReplyRule", "backToAutoReply", "selAndDeleteReplyRule", "backToAutoReply")) {
            page(action); identity();
        }
        assertEquals("notallow", sessions.getKeywordsFlagForUser("42"));
        assertEquals("notdelete", deletes.getDeleteKeywordFlagMap("42"));
    }

    @org.junit.jupiter.api.Test void cronSaveFailurePreservesCachedStateAndNavigation() throws Exception {
        wire("commonCallBack", new top.rezeguard.callBack.CommonCallBack());
        page("cronOption"); identity();
        assertEquals("close", sessions.getCrontabFlagForUser("42"));
        assertTrue(lastEdit().getText().contains("保存失败"));
        assertTrue(lastEdit().getText().contains("已关闭"));
        assertTrue(lastEdit().getReplyMarkup().getKeyboard().stream().flatMap(java.util.Collection::stream)
                .anyMatch(b -> "backMainMenu".equals(b.getCallbackData())));
    }

    @ParameterizedTest @ValueSource(strings={"antiFlood", "openAntiFloodFlag", "closeAntiFloodFlag", "setFloodTime", "setFloodInfoCount", "floodTime12", "floodInfoCount12"})
    void floodPagesKeepIdentityStateAndFailedSaveFeedback(String data) throws Exception {
        if (data.equals("closeAntiFloodFlag")) group.setAntifloodflag("open");
        page(data); identity();
        assertTrue(lastEdit().getText().contains("已开启") || lastEdit().getText().contains("已关闭"));
        if (data.startsWith("flood") || data.endsWith("AntiFloodFlag")) {
            assertTrue(lastEdit().getText().contains("保存失败"), lastEdit().getText());
        }
        assertTrue(lastEdit().getText().contains("5") && lastEdit().getText().contains("10"));
    }

    @ParameterizedTest @ValueSource(strings={"floodTime0", "floodTime999999999999", "floodTime<x>", "floodInfoCount-1", "floodInfoCount", "floodInfoCount21"})
    void invalidFloodCallbackDoesNotWrite(String data) throws Exception {
        page(data);
        verify(groups, never()).updateSelectiveByChatId(any(), anyString());
        identity(); assertTrue(lastEdit().getText().contains("无效"));
    }
}
