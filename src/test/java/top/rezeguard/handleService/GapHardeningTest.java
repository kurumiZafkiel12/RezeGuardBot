package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.callBack.CommonCallBack;
import top.rezeguard.callBack.deleteRuleCallBack.SetDeleteView;
import top.rezeguard.callBack.otherGroupSetting.NightModeAndReport;
import top.rezeguard.callBack.otherGroupSetting.NightSetting;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.scheduledTasks.HandleOption;
import top.rezeguard.scheduledTasks.OnlySendMessage;
import top.rezeguard.scheduledTasks.SchedulerService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.DeleteGropuRuleMap;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap;
import top.rezeguard.utils.ruleCacheMap.DeleteRuleCacheMap;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GapHardeningTest {

    @Mock GroupInfoService groups;
    @Mock CheckUser checkUser;
    @Mock SchedulerService scheduler;
    @Mock HandleOption handleOption;
    @Mock AbsSender sender;

    @Test
    void antiFloodServiceSkipsCorruptedLegacySettingWithoutCrashing() throws Exception {
        AntiFloodService service = new AntiFloodService();
        inject(service, "groupInfoService", groups);
        inject(service, "checkUser", checkUser);

        GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();
        group.setGroupid("-1001");
        group.setAntifloodflag("open");
        group.setAntifloodsetting("5,");
        when(groups.selAllByGroupId("-1001")).thenReturn(group);
        when(checkUser.isGroupAdmin(eq(sender), any(Update.class))).thenReturn(false);

        Update update = new Update();
        Message msg = new Message();
        msg.setChat(new Chat(-1001L, "supergroup"));
        msg.setFrom(new User(42L, "User", false));
        msg.setMessageId(10);
        update.setMessage(msg);

        assertDoesNotThrow(() -> service.checkFlood(sender, update));
        verifyNoInteractions(sender);
    }

    @Test
    void handleOptionIsolatesBrokenRuleAndPreventsCrossRuleMediaLeakage() {
        HandleOption option = new HandleOption();
        inject(option, "schedulerService", scheduler);
        inject(option, "groupInfoService", groups);

        GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();
        group.setGroupid("-1001");
        group.setCrontabflag("open");
        group.setNightmodeflag("close");
        when(groups.selAllByGroupId("-1001")).thenReturn(group);

        String keywords = "u1 | k1===0 0 12 * * ?&&photo=https://example.com/a.jpg&&crontab=OnlySendMessage、msg1、10"
                + "\n\nbroken-rule-without-separator"
                + "\n\nu3 | k3===0 0 13 * * ?&&crontab=OnlySendMessage、msg3、20";

        option.ruleHandle(sender, "-1001", "Group", keywords);

        verify(scheduler).clearAllJobs("-1001", "Group");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> mapCaptor = ArgumentCaptor.forClass(Map.class);
        verify(scheduler, times(2)).updateTrigger(anyString(), eq(OnlySendMessage.class), anyString(), anyString(), mapCaptor.capture());

        List<Map<String, Object>> captured = mapCaptor.getAllValues();
        assertEquals("https://example.com/a.jpg", captured.get(0).get("photoUrl"));
        assertNull(captured.get(1).get("photoUrl"), "Second rule must not inherit photoUrl from first rule");
        assertEquals("msg3", captured.get(1).get("text"));
    }

    @Test
    void handleOptionClearsJobsWhenKeywordsBecomeEmpty() {
        HandleOption option = new HandleOption();
        inject(option, "schedulerService", scheduler);
        inject(option, "groupInfoService", groups);

        option.ruleHandle(sender, "-1001", "Group", "");

        verify(scheduler).clearAllJobs("-1001", "Group");
        verifyNoMoreInteractions(scheduler);
        verifyNoInteractions(groups);
    }

    @Test
    void deletingRuleRollsBackCacheOnDbFailureAndClearsSchedulerOnSuccess() throws Exception {
        BotHelper bot = new BotHelper();
        AddRuleCacheMap addCache = new AddRuleCacheMap();
        DeleteRuleCacheMap deleteCache = new DeleteRuleCacheMap();
        DeleteGropuRuleMap ruleMap = new DeleteGropuRuleMap();
        SetDeleteView deleteView = new SetDeleteView();
        inject(deleteView, "addRuleCacheMap", addCache);
        inject(deleteView, "deleteRuleCacheMap", deleteCache);
        inject(deleteView, "sendContent", new SendContent());

        inject(bot, "addRuleCacheMap", addCache);
        inject(bot, "deleteRuleCacheMap", deleteCache);
        inject(bot, "deleteGropuRuleMap", ruleMap);
        inject(bot, "groupInfoService", groups);
        inject(bot, "handleOption", handleOption);
        inject(bot, "setDeleteView", deleteView);

        String userId = "9";
        addCache.updateUserMapping(userId, "-1001", "Group<1>", "notallow", "close", "open");
        addCache.setSettingsMessage(9L, 7);
        deleteCache.updateUserMapping(userId, "-1001", "Group<1>", "candelete");
        ruleMap.addRuleToGroup("-1001", "abcde-12345", "hi===hello");

        ChatMemberOwner owner = new ChatMemberOwner();
        owner.setUser(new User(9L, "Owner", false));
        when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember.class))).thenReturn(owner);

        // 1. DB update fails -> cache must be rolled back
        when(groups.updateSelectiveByChatId(any(GroupInfoWithBLOBs.class), eq("-1001"))).thenReturn(false);
        bot.handleCallbackQuery(sender, privateCallback(9L, 7, "abcde"));

        assertEquals("hi===hello", ruleMap.getAllRulesFromGroupId("-1001").getUuidToRuleMap().get("abcde-12345"));
        verify(handleOption, never()).ruleHandle(any(), any(), any(), any());

        // 2. DB update succeeds and leaves empty keywords -> handleOption must still be called to clear jobs
        GroupInfoWithBLOBs after = new GroupInfoWithBLOBs();
        after.setGroupid("-1001");
        after.setGroupname("Group<1>");
        after.setKeywords("");
        when(groups.updateSelectiveByChatId(any(GroupInfoWithBLOBs.class), eq("-1001"))).thenReturn(true);
        when(groups.selAllByGroupId("-1001")).thenReturn(after);

        bot.handleCallbackQuery(sender, privateCallback(9L, 7, "abcde"));
        verify(handleOption).ruleHandle(sender, "-1001", "Group<1>", "");
    }

    @Test
    void nightAndCronPagesEscapeGroupNameAndReportSaveFailure() throws Exception {
        AddRuleCacheMap addCache = new AddRuleCacheMap();
        addCache.updateUserMapping("9", "-1001", "A<B>&C", "notallow", "close", "close");
        SendContent sendContent = new SendContent();

        GroupInfoWithBLOBs current = new GroupInfoWithBLOBs();
        current.setGroupid("-1001");
        current.setGroupname("A<B>&C");
        current.setCrontabflag("close");
        current.setReportflag("close");
        current.setClearinfoflag("close");
        current.setChannelspamflag("close");
        current.setCansendmediaflag("close");
        current.setNightmodeflag("close");
        when(groups.selAllByGroupId("-1001")).thenReturn(current);
        when(groups.updateSelectiveByChatId(any(GroupInfoWithBLOBs.class), eq("-1001"))).thenReturn(false);

        CommonCallBack common = new CommonCallBack();
        inject(common, "sendContent", sendContent);
        inject(common, "addRuleCacheMap", addCache);
        inject(common, "groupInfoService", groups);
        inject(common, "schedulerService", scheduler);
        inject(common, "handleOption", handleOption);
        common.cronOption(sender, privateCallback(9L, 7, "cronOption"));

        NightModeAndReport other = new NightModeAndReport();
        inject(other, "sendContent", sendContent);
        inject(other, "addRuleCacheMap", addCache);
        inject(other, "groupInfoService", groups);
        other.reportToAdmin(sender, privateCallback(9L, 7, "reportToAdmin"));

        NightSetting night = new NightSetting();
        inject(night, "sendContent", sendContent);
        inject(night, "addRuleCacheMap", addCache);
        inject(night, "groupInfoService", groups);
        night.changeNightModeFlag(sender, privateCallback(9L, 7, "changeNightModeFlag"));

        ArgumentCaptor<EditMessageText> edits = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender, times(3)).execute(edits.capture());
        for (EditMessageText edit : edits.getAllValues()) {
            assertTrue(edit.getText().contains("A&lt;B&gt;&amp;C"), edit.getText());
            assertTrue(edit.getText().contains("保存失败，请重试。"), edit.getText());
        }
    }

    @Test
    void groupStartAutoBindsAndCreatesMissingGroupInfoWhenPermissionsReady() throws Exception {
        BotHelper bot = new BotHelper() {
            @Override long botId() { return 777L; }
        };
        top.rezeguard.utils.TimerDelete timerDelete = mock(top.rezeguard.utils.TimerDelete.class);
        injectInto(BotHelper.class, bot, "groupInfoService", groups);
        injectInto(BotHelper.class, bot, "checkUser", checkUser);
        injectInto(BotHelper.class, bot, "sendContent", new SendContent());
        injectInto(BotHelper.class, bot, "timerDelete", timerDelete);

        org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator botAdmin =
                new org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator();
        botAdmin.setCanDeleteMessages(true);
        botAdmin.setCanRestrictMembers(true);
        ChatMemberOwner owner = new ChatMemberOwner();
        owner.setUser(new User(9L, "Owner", false));
        when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember.class)))
                .thenReturn(botAdmin, owner);
        when(checkUser.fetchHighAdminList(eq(sender), any(Update.class))).thenReturn("9");
        when(groups.updateSelectiveByChatId(any(GroupInfoWithBLOBs.class), eq("-1009"))).thenReturn(false);

        Chat chat = new Chat(-1009L, "supergroup");
        chat.setTitle("测试2");
        Message msg = new Message();
        msg.setChat(chat);
        msg.setFrom(new User(9L, "Owner", false));
        msg.setText("/start@RezeGuardBot start");
        Update update = new Update();
        update.setMessage(msg);

        bot.sendGroupStart(sender, update, null);

        ArgumentCaptor<GroupInfoWithBLOBs> created = ArgumentCaptor.forClass(GroupInfoWithBLOBs.class);
        verify(groups).addGroup(created.capture(), eq(true));
        assertEquals("-1009", created.getValue().getGroupid());
        assertEquals("9", created.getValue().getOwnerandanonymousadmins());
        verify(timerDelete).sendTimedMessage(eq(sender), any(), eq(60));
    }

    @Test
    void newMemberVerificationSkipsBotsAndDeduplicatesActiveSessions() throws Exception {
        NewMemberIntoGroup handler = new NewMemberIntoGroup();
        top.rezeguard.sqlService.BotRecordService records = mock(top.rezeguard.sqlService.BotRecordService.class);
        top.rezeguard.utils.AdminList admins = mock(top.rezeguard.utils.AdminList.class);
        top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap cache = new top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap();
        inject(handler, "groupInfoService", groups);
        inject(handler, "botRecordService", records);
        inject(handler, "adminList", admins);
        inject(handler, "captchaManagerCacheMap", cache);

        GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();
        group.setGroupid("-1001");
        group.setIntogroupcheckflag("open");
        group.setCaptchamode("emoji");
        when(groups.selAllByGroupId("-1001")).thenReturn(group);
        when(admins.getAdmins(sender, "-1001")).thenReturn(List.of());

        // 1. Joining bot must never receive captcha
        Update botJoin = new Update();
        Message joinMsg = new Message();
        joinMsg.setChat(new Chat(-1001L, "supergroup"));
        joinMsg.setDate(1700000000);
        botJoin.setMessage(joinMsg);
        User otherBot = new User(9158841820L, "Roxy", true);
        handler.handleMessage(sender, botJoin, otherBot);
        verifyNoInteractions(sender);

        // 2. Human with an already active captcha messageId must not get a duplicate prompt
        cache.updateUserMapping("42", "-1001", 0, 555);
        User human = new User(42L, "Human", false);
        handler.handleMessage(sender, botJoin, human);
        verifyNoInteractions(sender);
    }

    @Test
    void adminAllowCleansUpWhenTargetIsAlreadyAdminOrUnrestricted() throws Exception {
        top.rezeguard.utils.groupCaptch.AdminAllow allow = new top.rezeguard.utils.groupCaptch.AdminAllow();
        top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser restrict = mock(top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser.class);
        top.rezeguard.utils.TimerDelete timer = mock(top.rezeguard.utils.TimerDelete.class);
        top.rezeguard.utils.groupCaptch.CaptchaManager cm = mock(top.rezeguard.utils.groupCaptch.CaptchaManager.class);
        top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap cache = new top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap();
        inject(allow, "restrictOrUnrestrictUser", restrict);
        inject(allow, "timerDelete", timer);
        inject(allow, "captchaManager", cm);
        inject(allow, "captchaManagerCacheMap", cache);

        cache.updateUserMapping("9158841820", "-1001", 0, 88);
        when(restrict.unrestrictUser(sender, 9158841820L, "-1001")).thenReturn(false);
        when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember.class)))
                .thenReturn(new org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator());

        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        allow.allow(sender, 9158841820L, "-1001", 88, answer, true);

        assertNull(cache.getMessageIdForUser("9158841820", "-1001"));
        verify(timer).deleteByMessageIdImmediately(sender, "-1001", 88);
        assertTrue(answer.getText().contains("已清理验证消息"));
    }

    private Update privateCallback(long userId, int msgId, String data) {
        Message message = new Message();
        message.setChat(new Chat(userId, "private"));
        message.setMessageId(msgId);
        CallbackQuery query = new CallbackQuery();
        query.setId("cb");
        query.setFrom(new User(userId, "Owner", false));
        query.setMessage(message);
        query.setData(data);
        Update update = new Update();
        update.setCallbackQuery(query);
        return update;
    }

    private static void inject(Object target, String fieldName, Object value) {
        injectInto(target.getClass(), target, fieldName, value);
    }

    private static void injectInto(Class<?> type, Object target, String fieldName, Object value) {
        try {
            Field field = type.getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
