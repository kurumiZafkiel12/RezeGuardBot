package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberMember;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.TextNormalizer;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ModerationSuiteExpansionTest {

    @Mock JdbcTemplate db;
    @Mock BotRecordService botRecordService;
    @Mock GroupInfoService groupInfoService;
    @Mock AuditLogService audit;
    @Mock CheckUser checkUser;
    @Mock TimerDelete timerDelete;
    @Mock RestrictOrUnrestrictUser restrictUser;
    @Mock AbsSender sender;

    @Test
    void textNormalizerFoldsTraditionalFullWidthZeroWidthAndObfuscation() {
        assertTrue(TextNormalizer.containsPhrase("免費領取廣告優惠！", "免费领取广告"));
        assertTrue(TextNormalizer.containsPhrase("广 告 · 兼_职", "广告兼职"));
        assertTrue(TextNormalizer.containsPhrase("加\u200B我\u200C微\u200D信", "加我微信"));
        assertTrue(TextNormalizer.containsPhrase("ＨＴＴＰＳ：／／ＥＸＡＭＰＬＥ．ＣＯＭ", "https://example.com"));
        assertFalse(TextNormalizer.containsPhrase("正常技术交流", "赌博"));
    }

    @Test
    void guardPolicyEnforcesLinksAndNewcomerCooldownAndSkipsTrustedUsers() throws Exception {
        GroupGuardPolicyService service = new GroupGuardPolicyService(db, botRecordService, audit, checkUser, timerDelete);
        GroupGuardPolicyService.LockPolicy policy = new GroupGuardPolicyService.LockPolicy(true, false, false, false, 30);

        when(db.query(contains("group_content_locks"), any(RowMapper.class), eq(-1001L))).thenReturn(List.of(policy));
        when(checkUser.isGroupAdmin(eq(sender), any(Update.class))).thenReturn(false);

        // 1. Trusted user is exempted
        when(db.queryForObject(contains("group_trusted_users"), eq(Integer.class), eq(-1001L), eq(10L))).thenReturn(1);
        Update trustedMsg = groupMessage(-1001L, 10L, 50, "check https://spam.test");
        assertFalse(service.checkAndEnforce(sender, trustedMsg));
        verifyNoInteractions(sender);

        when(sender.execute(any(DeleteMessage.class))).thenReturn(true);
        // 2. Regular user sending link is deleted
        when(db.queryForObject(contains("group_trusted_users"), eq(Integer.class), eq(-1001L), eq(11L))).thenReturn(0);
        Update linkMsg = groupMessage(-1001L, 11L, 51, "visit https://spam.test now");
        assertTrue(service.checkAndEnforce(sender, linkMsg));
        verify(sender).execute(new DeleteMessage("-1001", 51));
        verify(audit).record(eq("-1001"), eq("11"), eq("LOCK_DELETE"), contains("链接"), isNull(), eq(51));

        // 3. Newcomer sending forwarded message within cooldown is deleted even when lockForwards=false
        GroupGuardPolicyService.LockPolicy cooldownOnly = new GroupGuardPolicyService.LockPolicy(false, false, false, false, 30);
        when(db.query(contains("group_content_locks"), any(RowMapper.class), eq(-1001L))).thenReturn(List.of(cooldownOnly));
        BotRecord newcomer = new BotRecord();
        newcomer.setJointimestamp(String.valueOf(System.currentTimeMillis() - 60_000L));
        when(botRecordService.selBotRecordByGidAndUid("-1001", "11")).thenReturn(newcomer);

        Update fwdMsg = groupMessage(-1001L, 11L, 52, "forwarded promo");
        fwdMsg.getMessage().setForwardDate(1700000000);
        assertTrue(service.checkAndEnforce(sender, fwdMsg));
        verify(sender).execute(new DeleteMessage("-1001", 52));
    }

    @Test
    void warnReachesLimitAndMutesTargetAndPurgeDeletesRange() throws Exception {
        GroupGuardPolicyService guard = mock(GroupGuardPolicyService.class);
        AdminModerationCommands commands = new AdminModerationCommands(db, audit, checkUser, timerDelete, restrictUser, guard) {
            @Override String botName() { return "RezeGuardBot"; }
        };

        when(checkUser.hasLivePermission(eq(sender), any(Message.class), any(CheckUser.Permission.class)))
                .thenReturn(true);
        when(restrictUser.restrictUser(sender, 42L, "-1001", 3600L)).thenReturn(true);
        when(db.query(contains("group_warn_settings"), any(RowMapper.class), eq(-1001L)))
                .thenReturn(List.of(new AdminModerationCommands.WarnSettings(2, "mute", 30)));
        when(db.queryForObject(contains("group_user_warnings"), eq(Integer.class), eq(-1001L), eq(42L), anyLong()))
                .thenReturn(2);
        when(sender.execute(any(GetChatMember.class))).thenReturn(new ChatMemberMember());

        Update warnUpdate = groupMessage(-1001L, 9L, 100, "/warn 发广告");
        Message targetMsg = new Message();
        targetMsg.setMessageId(98);
        targetMsg.setFrom(new User(42L, "Spammer", false));
        warnUpdate.getMessage().setReplyToMessage(targetMsg);

        assertTrue(commands.handleGroupCommand(sender, warnUpdate));
        verify(restrictUser).restrictUser(sender, 42L, "-1001", 3600L);
        verify(audit).record(eq("-1001"), eq("42"), eq("ADMIN_WARN_LIMIT"), contains("禁言"), isNull(), eq(98));

        // Purge from 98 to 100
        when(sender.execute(any(DeleteMessage.class))).thenReturn(true);
        Update purgeUpdate = groupMessage(-1001L, 9L, 100, "/purge");
        purgeUpdate.getMessage().setReplyToMessage(targetMsg);
        assertTrue(commands.handleGroupCommand(sender, purgeUpdate));
        verify(sender).execute(new DeleteMessage("-1001", 100));
        verify(sender).execute(new DeleteMessage("-1001", 99));
        verify(sender).execute(new DeleteMessage("-1001", 98));
    }

    @Test
    void punishmentFailureKeepsWarningsAndRetryDoesNotAddAnother() throws Exception {
        AdminModerationCommands commands = new AdminModerationCommands(db, audit, checkUser, timerDelete,
                restrictUser, mock(GroupGuardPolicyService.class));
        when(db.query(contains("group_warn_settings"), any(RowMapper.class), eq(-1001L)))
                .thenReturn(List.of(new AdminModerationCommands.WarnSettings(2, "mute", 30)));
        when(db.queryForObject(contains("group_user_warnings"), eq(Integer.class), eq(-1001L), eq(42L), anyLong()))
                .thenReturn(2);
        when(restrictUser.restrictUser(sender, 42L, "-1001", 3600L)).thenReturn(false, true);
        String cleanup = "DELETE FROM group_user_warnings WHERE group_id=? AND user_id=?";

        assertTrue(commands.recordAutomatedWarning(sender, "-1001", 42L, "命中规则", 98).contains("已保留警告"));
        verify(db, never()).update(cleanup, -1001L, 42L);
        verify(audit).record(eq("-1001"), eq("42"), eq("WARN_PUNISH_PENDING"),
                contains("未获 Telegram 确认"), isNull(), eq(98));

        when(checkUser.hasLivePermission(eq(sender), any(Message.class), eq(CheckUser.Permission.RESTRICT_MEMBERS)))
                .thenReturn(true);
        when(sender.execute(any(GetChatMember.class))).thenReturn(new ChatMemberMember());
        Update retry = groupMessage(-1001L, 9L, 100, "/warnretry");
        Message target = new Message();
        target.setMessageId(98);
        target.setFrom(new User(42L, "Member", false));
        retry.getMessage().setReplyToMessage(target);
        assertTrue(commands.handleGroupCommand(sender, retry));
        verify(db).update(cleanup, -1001L, 42L);
        verify(db, times(1)).update(startsWith("INSERT INTO group_user_warnings"), eq(-1001L), eq(42L),
                anyLong(), anyString(), anyLong(), anyLong());
    }

    @Test
    void verificationPreviewRendersAllModesAndValidatesAnswers() throws Exception {
        VerificationPreviewService preview = new VerificationPreviewService(new SendContent()) {
            @Override String botName() { return "RezeGuardBot"; }
        };

        Update menuCb = privateCallback(9L, 10, "previewVerifyMenu");
        preview.showPreviewMenu(sender, menuCb, "测试2", "-1001");
        ArgumentCaptor<EditMessageText> editCaptor = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender).execute(editCaptor.capture());
        assertTrue(editCaptor.getValue().getText().contains("验证方式预览"));

        // Emoji mode preview
        preview.showModePreview(sender, privateCallback(9L, 10, "previewVerifyMode:emoji"), "emoji", "测试2", "-1001");
        // Compute mode preview
        preview.showModePreview(sender, privateCallback(9L, 10, "previewVerifyMode:compute"), "compute", "测试2", "-1001");
        // Join channel preview with real linked channel URL button + no &middot; entity
        Field cuField = VerificationPreviewService.class.getDeclaredField("checkUser");
        cuField.setAccessible(true);
        cuField.set(preview, checkUser);
        when(checkUser.getLinkedChatInfo(sender, "-1001")).thenReturn(java.util.Map.of(
                "LinkedChatId", "-100999",
                "LinkedChatString", "https://t.me/test_channel",
                "LinkedChatTitle", "测试频道"));
        clearInvocations(sender);
        preview.showModePreview(sender, privateCallback(9L, 10, "previewVerifyMode:joinChannel"), "joinChannel", "测试2", "-1001");
        ArgumentCaptor<EditMessageText> channelEdit = ArgumentCaptor.forClass(EditMessageText.class);
        verify(sender).execute(channelEdit.capture());
        assertFalse(channelEdit.getValue().getText().contains("&middot;"));
        assertTrue(channelEdit.getValue().getText().contains("预览 · 关注关联频道"));
        assertEquals("https://t.me/test_channel",
                channelEdit.getValue().getReplyMarkup().getKeyboard().get(0).get(0).getUrl());

        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        preview.handlePreviewAnswer(sender, privateCallback(9L, 10, "previewVerifyAns:channel"), answer, "previewVerifyAns:channel");
        assertTrue(answer.getText().contains("预览通过"));
        verify(sender).execute(answer);
    }

    @Test
    void captchaCacheMapPersistsAndRestoresSessionFromRedis() throws Exception {
        CaptchaManagerCacheMap cache = new CaptchaManagerCacheMap();
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        Field field = CaptchaManagerCacheMap.class.getDeclaredField("redis");
        field.setAccessible(true);
        field.set(cache, redis);

        cache.updateUserMapping("42", "-1001", 2, 77);
        verify(ops).set(eq("reze:captcha:session:42:-1001"), eq("2:77"), any(Duration.class));

        // Simulate restart: new instance with empty local map restores from Redis
        CaptchaManagerCacheMap restarted = new CaptchaManagerCacheMap();
        field.set(restarted, redis);
        when(ops.get("reze:captcha:session:42:-1001")).thenReturn("2:77");
        assertEquals(77, restarted.getMessageIdForUser("42", "-1001"));
        assertEquals(2, restarted.getAttemptForUser("42", "-1001"));

        restarted.clearMappingsForUser("42", "-1001");
        verify(redis).delete("reze:captcha:session:42:-1001");
    }

    @Test
    void configTransferCopiesLocksWarnsAndBaseSwitchesAcrossGroups() {
        GroupGuardPolicyService guard = mock(GroupGuardPolicyService.class);
        AdminModerationCommands adminCmds = mock(AdminModerationCommands.class);
        ModerationRules rules = mock(ModerationRules.class);
        GroupConfigTransferService transfer = new GroupConfigTransferService(groupInfoService, guard, adminCmds, rules, audit);

        GroupInfoWithBLOBs src = new GroupInfoWithBLOBs();
        src.setGroupid("-1001");
        src.setGroupname("源群");
        src.setAntifloodflag("open");
        src.setAntifloodsetting("5,5");
        src.setAntiraidflag("open");
        GroupInfoWithBLOBs dst = new GroupInfoWithBLOBs();
        dst.setGroupid("-1002");
        dst.setGroupname("目标群");

        when(groupInfoService.selAllByGroupId("-1001")).thenReturn(src);
        when(groupInfoService.selAllByGroupId("-1002")).thenReturn(dst);
        when(groupInfoService.updateSelectiveByChatId(any(GroupInfoWithBLOBs.class), eq("-1002"))).thenReturn(true);
        when(guard.getPolicy("-1001")).thenReturn(new GroupGuardPolicyService.LockPolicy(true, true, false, false, 10));
        when(adminCmds.getWarnSettings("-1001")).thenReturn(new AdminModerationCommands.WarnSettings(4, "kick", 15));
        when(rules.policy("-1001")).thenReturn(new ModerationRules.Policy(false, true));
        when(rules.list("-1001")).thenReturn(List.of(new ModerationRules.Rule(1L, "phrase", "广告")));
        when(rules.add("-1002", 9L, "phrase", "广告")).thenReturn(true);

        String result = transfer.copyConfig("-1001", "-1002", 9L);
        assertTrue(result.contains("已将群 -1001"));
        assertTrue(result.contains("1 条文字规则"));
        verify(guard).savePolicy(eq("-1002"), eq(9L), any());
        verify(adminCmds).saveWarnSettings(eq("-1002"), eq(9L), any());
    }

    private Update groupMessage(long chatId, long userId, int msgId, String text) {
        Message msg = new Message();
        msg.setChat(new Chat(chatId, "supergroup"));
        msg.setFrom(new User(userId, "Tester", false));
        msg.setMessageId(msgId);
        msg.setText(text);
        Update update = new Update();
        update.setMessage(msg);
        return update;
    }

    private Update privateCallback(long userId, int msgId, String data) {
        Message msg = new Message();
        msg.setChat(new Chat(userId, "private"));
        msg.setMessageId(msgId);
        CallbackQuery cb = new CallbackQuery();
        cb.setId("cb");
        cb.setFrom(new User(userId, "Owner", false));
        cb.setMessage(msg);
        cb.setData(data);
        Update update = new Update();
        update.setCallbackQuery(cb);
        return update;
    }
}
