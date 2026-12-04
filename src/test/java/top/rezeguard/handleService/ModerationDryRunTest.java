package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.TaskScheduler;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.MessageEntity;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GlobalBanService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.aiMessageCheck.AuditStatus;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ModerationDryRunTest {
    private static final String GROUP = "-1001";
    private static final long USER = 42L;
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final CheckUser users = mock(CheckUser.class);
    private final AbsSender sender = mock(AbsSender.class);
    private final ModerationDryRun trial = new ModerationDryRun(db, audit);

    @Test
    void settingsAreGroupScopedAndOnlyChangedSettingsAreAudited() {
        when(db.update(startsWith("INSERT IGNORE"), eq(-1001L))).thenReturn(1, 0);
        when(db.queryForList(contains("group_moderation_dry_run"), eq(Long.class), eq(-1001L)))
                .thenReturn(List.of(-1001L));
        trial.setEnabled(GROUP, 9, true);
        trial.setEnabled(GROUP, 9, true);
        assertTrue(trial.enabled(GROUP));
        assertFalse(trial.enabled("-1002"));
        verify(audit, times(1)).record(GROUP, "9", "MOD_DRY_RUN_SETTINGS", "开启试运行", null, null);
        trial.latest(GROUP);
        verify(audit).latestByGroup(GROUP, List.of("MOD_DRY_RUN"));
    }

    @Test
    void textRuleUsesSameMatcherButNeverDeletesInTrial() throws Exception {
        enabled();
        AuditStatus status = mock(AuditStatus.class);
        ModerationRules rules = new ModerationRules(db, mock(StringRedisTemplate.class), audit, status, users);
        wire(rules, "dryRun", trial);
        when(db.query(contains("FROM moderation_rule "), any(RowMapper.class), eq(-1001L)))
                .thenReturn(List.of(new ModerationRules.Rule(7, "phrase", "广告")));
        Update update = message(22, "广告内容");
        assertTrue(rules.check(sender, update));
        verifyNoInteractions(sender);
        verify(audit).record(GROUP, "42", "MOD_DRY_RUN", "文字规则 · 规则 #7 · phrase · 预计删除消息", null, 22);
        verify(status).record(GROUP, AuditStatus.Outcome.OBSERVED);
    }

    @Test
    void advertisingPreviewReviewsWarningThresholdWithoutChangingWarnings() throws Exception {
        enabled();
        TimerDelete timer = mock(TimerDelete.class);
        RestrictOrUnrestrictUser restriction = mock(RestrictOrUnrestrictUser.class);
        AdminModerationCommands warnings = mock(AdminModerationCommands.class);
        SuperAntiAdService ads = new SuperAntiAdService(db, audit, mock(BotRecordService.class), users,
                timer, restriction, mock(GroupGuardPolicyService.class), warnings);
        wire(ads, "dryRun", trial);
        when(db.query(contains("group_antiad_policy"), any(RowMapper.class), eq(-1001L))).thenReturn(List.of(
                new SuperAntiAdService.AntiAdPolicy(true, true, false, false, false, false, false, "warn")));
        when(warnings.previewAutomatedWarning(GROUP, USER)).thenReturn("记警告（3/3），达到门槛后永久封禁");
        Update update = message(22, "广告");
        MessageEntity link = new MessageEntity();
        link.setType("text_link");
        link.setOffset(0);
        link.setLength(2);
        link.setUrl("https://example.invalid");
        update.getMessage().setEntities(List.of(link));
        assertTrue(ads.checkAndEnforce(sender, update));
        verify(warnings).previewAutomatedWarning(GROUP, USER);
        verifyNoMoreInteractions(warnings);
        verifyNoInteractions(sender, timer, restriction);
        verify(audit).record(GROUP, "42", "MOD_DRY_RUN",
                "超强去广告 · 包含隐藏超链接 · 预计删除消息并记警告（3/3），达到门槛后永久封禁", null, 22);
    }

    @Test
    void floodDoesNotWritePunishmentCountersOrCarryTrialMessagesIntoEnforcement() throws Exception {
        enabled();
        GroupInfoService groups = mock(GroupInfoService.class);
        GroupInfoWithBLOBs settings = new GroupInfoWithBLOBs();
        settings.setAntifloodflag("open");
        settings.setAntifloodsetting("20,2");
        when(groups.selAllByGroupId(GROUP)).thenReturn(settings);
        BotRecordService records = mock(BotRecordService.class);
        BotRecord existing = new BotRecord();
        existing.setFloodcount(3);
        when(records.selBotRecordByGidAndUid(GROUP, "42")).thenReturn(existing);
        GlobalBanService bans = mock(GlobalBanService.class);
        RestrictOrUnrestrictUser restriction = mock(RestrictOrUnrestrictUser.class);
        TimerDelete notices = mock(TimerDelete.class);
        AntiFloodService flood = new AntiFloodService();
        wire(flood, "dryRun", trial);
        wire(flood, "groupInfoService", groups);
        wire(flood, "checkUser", users);
        wire(flood, "botRecordService", records);
        wire(flood, "globalBanService", bans);
        wire(flood, "restrictOrUnrestrictUser", restriction);
        wire(flood, "timerDelete", notices);

        for (int i = 1; i <= 5; i++) flood.checkFlood(sender, message(i, "testing"));
        verify(records).selBotRecordByGidAndUid(GROUP, "42");
        verifyNoMoreInteractions(records);
        verify(audit).record(GROUP, "42", "MOD_DRY_RUN", "防刷屏 · 按当前正式累计，第 4 次触发 · 预计删除 3 条消息，永久禁言",
                null, 3);
        when(db.queryForList(contains("group_moderation_dry_run"), eq(Long.class), eq(-1001L)))
                .thenReturn(List.of());
        flood.checkFlood(sender, message(6, "first live message"));
        verifyNoInteractions(sender, restriction, bans, notices);
    }

    @Test
    void floodCountsOneAlbumAndSkipsEditedAndRepeatedMessages() throws Exception {
        enabled();
        GroupInfoService groups = mock(GroupInfoService.class);
        GroupInfoWithBLOBs settings = new GroupInfoWithBLOBs();
        settings.setAntifloodflag("open");
        settings.setAntifloodsetting("20,2");
        when(groups.selAllByGroupId(GROUP)).thenReturn(settings);
        AntiFloodService flood = new AntiFloodService();
        wire(flood, "dryRun", trial);
        wire(flood, "groupInfoService", groups);
        wire(flood, "checkUser", users);
        wire(flood, "botRecordService", mock(BotRecordService.class));

        for (int i = 1; i <= 8; i++) {
            Update album = message(i, "caption");
            album.getMessage().setMediaGroupId("album-1");
            flood.checkFlood(sender, album);
        }
        Update edited = message(90, "edited");
        edited.setEditedMessage(edited.getMessage());
        flood.checkFlood(sender, edited);
        Update repeated = message(91, "first");
        flood.checkFlood(sender, repeated);
        flood.checkFlood(sender, repeated);
        verifyNoInteractions(audit, sender);
        flood.checkFlood(sender, message(92, "second"));
        verify(audit).record(GROUP, "42", "MOD_DRY_RUN",
                "防刷屏 · 按当前正式累计，第 1 次触发 · 预计删除 10 条消息，警告", null, 92);
    }

    @Test
    void trialSkipsNewAndPreviouslyScheduledKeywordDeletions() throws Exception {
        TimerDelete timer = new TimerDelete();
        wire(timer, "checkUser", users);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        wire(timer, "taskScheduler", scheduler);
        MessageHandle handler = new MessageHandle();
        wire(handler, "timerDelete", timer);
        wire(handler, "moderationRules", mock(ModerationRules.class));
        wire(handler, "checkUser", users);
        wire(handler, "dryRun", trial);
        KeywordsFormat rule = new KeywordsFormat();
        rule.setRegex("广告");
        rule.getRuleMap().put("DeleteAfterXSeconds", "5");
        assertTrue(handler.processUserMessage(sender, message(1, "广告"), List.of(rule)));
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(task.capture(), any(Instant.class));

        enabled();
        task.getValue().run();
        assertTrue(handler.processUserMessage(sender, message(2, "广告"), List.of(rule)));
        verifyNoMoreInteractions(scheduler);
        verify(sender, never()).execute(any(DeleteMessage.class));
        verify(audit).record(GROUP, "42", "MOD_DRY_RUN", "旧关键词删除规则 · 预计删除已排程的消息", null, 1);
        verify(audit).record(GROUP, "42", "MOD_DRY_RUN", "旧关键词删除规则 · 预计5 秒后删除消息", null, 2);
    }

    private void enabled() {
        when(db.queryForList(contains("group_moderation_dry_run"), eq(Long.class), eq(-1001L)))
                .thenReturn(List.of(-1001L));
    }

    private static void wire(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Update message(int id, String text) {
        Message message = new Message();
        message.setChat(new Chat(-1001L, "supergroup"));
        message.setFrom(new User(USER, "Member", false));
        message.setMessageId(id);
        message.setText(text);
        Update update = new Update();
        update.setMessage(message);
        return update;
    }
}
