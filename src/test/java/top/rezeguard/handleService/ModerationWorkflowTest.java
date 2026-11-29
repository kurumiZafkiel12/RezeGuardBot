package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.TaskScheduler;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberRestricted;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.aiMessageCheck.AuditStatus;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ModerationWorkflowTest {
    private static final long GROUP = -1001;
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final GroupInfoService groups = mock(GroupInfoService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final AbsSender sender = mock(AbsSender.class);

    @Test
    void raidUsesPersistedEndAndNeverReleasesAnIndependentMute() throws Exception {
        long now = Instant.now().getEpochSecond();
        int until = Math.toIntExact(now + 120);
        when(db.queryForList(startsWith("SELECT ends_at"), eq(Long.class), eq(GROUP))).thenReturn(List.of((long) until));
        TaskScheduler scheduler = mock(TaskScheduler.class);
        AntiRaidService afterRestart = new AntiRaidService(db, groups, mock(BotRecordService.class), audit, scheduler);
        assertEquals(until, afterRestart.currentEnd(GROUP));

        // A later, unrelated restriction remains in force during cleanup of the old incident.
        when(db.queryForList(startsWith("SELECT ends_at"), eq(Long.class), eq(GROUP))).thenReturn(List.of());
        when(db.queryForList(startsWith("SELECT group_id FROM raid_incident"), eq(Long.class), anyLong())).thenReturn(List.of());
        when(db.query(startsWith("SELECT r.group_id"), any(RowMapper.class), anyLong()))
                .thenReturn(List.of(new long[]{GROUP, 50, until}));
        ChatMemberRestricted independent = new ChatMemberRestricted();
        independent.setUntilDate(until + 60);
        when(sender.execute(any(GetChatMember.class))).thenReturn(independent);
        org.mockito.ArgumentCaptor<Runnable> job = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        afterRestart.startRecovery(sender);
        verify(scheduler).scheduleWithFixedDelay(job.capture(), eq(15000L));
        job.getValue().run();
        verify(sender, never()).execute(any(RestrictChatMember.class));
        verify(db).update(startsWith("DELETE FROM raid_restriction WHERE group_id"), eq(GROUP), eq(50L), eq(until));
    }

    @Test
    void raidReturnsToCleanupQueueWhenTelegramDoesNotConfirmRelease() throws Exception {
        int until = Math.toIntExact(Instant.now().getEpochSecond() + 120);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        when(db.queryForList(startsWith("SELECT group_id FROM raid_incident"), eq(Long.class), anyLong())).thenReturn(List.of());
        when(db.query(startsWith("SELECT r.group_id"), any(RowMapper.class), anyLong()))
                .thenReturn(List.of(new long[]{GROUP, 50, until}));
        when(db.queryForList(startsWith("SELECT ends_at"), eq(Long.class), eq(GROUP))).thenReturn(List.of());
        ChatMemberRestricted owned = new ChatMemberRestricted();
        owned.setUntilDate(until);
        when(sender.execute(any(GetChatMember.class))).thenReturn(owned);
        when(sender.execute(any(RestrictChatMember.class))).thenReturn(false, true);
        AntiRaidService service = new AntiRaidService(db, groups, mock(BotRecordService.class), audit, scheduler);
        org.mockito.ArgumentCaptor<Runnable> job = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        service.startRecovery(sender);
        verify(scheduler).scheduleWithFixedDelay(job.capture(), eq(15000L));

        job.getValue().run();

        verify(db).update(startsWith("UPDATE raid_restriction SET retry_at"), anyLong(), eq(GROUP), eq(50L), eq(until));
        verify(db, never()).update(startsWith("DELETE FROM raid_restriction WHERE group_id"), eq(GROUP), eq(50L), eq(until));
        verifyNoInteractions(audit);

        job.getValue().run();
        verify(db).update(startsWith("DELETE FROM raid_restriction WHERE group_id"), eq(GROUP), eq(50L), eq(until));
        verify(audit).record(Long.toString(GROUP), "50", "RAID_RESTORED", "Telegram 已确认解除本轮限制", null, null);
    }

    @Test
    void replyReportDeduplicatesTheSameReporterAndKeepsTheTarget() {
        GroupInfoWithBLOBs settings = new GroupInfoWithBLOBs();
        settings.setReportflag("open");
        when(groups.selAllByGroupId(Long.toString(GROUP))).thenReturn(settings);
        when(db.queryForObject(startsWith("SELECT id,message_id"), any(RowMapper.class), eq(GROUP), eq(90)))
                .thenReturn(new ReportInbox.Report(7, 90, 50L, "pending", null));
        when(db.update(startsWith("INSERT IGNORE INTO moderator_report_vote"),
                eq(42L), eq("引流请求"), anyLong(), eq(7L))).thenReturn(1, 0);
        TimerDelete timer = mock(TimerDelete.class);
        ReportInbox service = new ReportInbox(db, groups, audit, timer);
        Message target = new Message();
        target.setMessageId(90);
        target.setFrom(new User(50L, "Target", false));
        Message command = new Message();
        command.setChat(new Chat(GROUP, "supergroup"));
        command.setMessageId(91);
        command.setText("/report@RezeTestBot 引流请求");
        command.setFrom(new User(42L, "Reporter", false));
        command.setReplyToMessage(target);

        assertTrue(service.onGroupMessage(sender, command, "RezeTestBot"));
        assertTrue(service.onGroupMessage(sender, command, "RezeTestBot"));

        verify(audit, times(1)).record(Long.toString(GROUP), "42", "REPORT_SUBMITTED", "举报 #7", null, 90);
        org.mockito.ArgumentCaptor<Object> notice = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(timer, times(2)).sendTimedMessage(eq(sender), notice.capture(), eq(15));
        assertTrue(((SendMessage) notice.getAllValues().get(1)).getText().contains("已经举报"));
    }

    @Test
    void lostDeleteResponseKeepsReportRecoverableWithoutClaimingSuccess() throws Exception {
        ReportInbox service = new ReportInbox(db, groups, audit, mock(TimerDelete.class));
        when(db.query(startsWith("SELECT id,message_id"), any(RowMapper.class), eq(GROUP), eq(7L)))
                .thenReturn(List.of(new ReportInbox.Report(7, 90, 50L, "pending", null)),
                        List.of(new ReportInbox.Report(7, 90, 50L, "deleting", 9L)));
        when(db.update(startsWith("UPDATE moderator_report SET state='deleting'"),
                eq(9L), anyLong(), eq(GROUP), eq(7L))).thenReturn(1);
        when(sender.execute(any(DeleteMessage.class))).thenThrow(new TelegramApiException("request timed out"));
        assertTrue(service.decide(sender, GROUP, 7, 9, true).contains("可重新尝试"));
        assertTrue(service.decide(sender, GROUP, 7, 9, false).contains("先重试删除"));
        verifyNoInteractions(audit);
        assertTrue(ReportInbox.alreadyAbsent(400, "Bad Request: message to delete not found"));
        assertFalse(ReportInbox.alreadyAbsent(400, "message can't be deleted"));
    }

    @Test
    void staleStopCannotEndANewerRaidIncident() {
        AntiRaidService service = new AntiRaidService(db, groups, mock(BotRecordService.class), audit, mock(TaskScheduler.class));
        assertFalse(service.stop(GROUP, 9, 1234));
        verify(db).update(startsWith("UPDATE raid_incident SET cleared_at"), anyLong(), eq(GROUP), eq(1234L), anyLong());
        verifyNoInteractions(audit);
    }

    @Test
    void terminalReportCannotDeleteAgain() throws Exception {
        ReportInbox service = new ReportInbox(db, groups, audit, mock(TimerDelete.class));
        when(db.query(startsWith("SELECT id,message_id"), any(RowMapper.class), eq(GROUP), eq(7L)))
                .thenReturn(List.of(new ReportInbox.Report(7, 90, 50L, "deleted", 9L)));
        assertEquals("该举报已处理。", service.decide(sender, GROUP, 7, 9, true));
        verifyNoInteractions(sender, audit);
    }

    @Test
    void observationRecordsHitWithoutDeletingAndExecutionRequiresTelegramConfirmation() throws Exception {
        AuditStatus status = new AuditStatus();
        ModerationRules rules = new ModerationRules(db, mock(StringRedisTemplate.class), audit, status, mock(CheckUser.class));
        when(db.query(startsWith("SELECT mode"), any(RowMapper.class), eq(GROUP)))
                .thenReturn(List.of(new ModerationRules.Policy(true, false)), List.of(new ModerationRules.Policy(false, false)));
        when(db.query(startsWith("SELECT id,kind,value"), any(RowMapper.class), eq(GROUP)))
                .thenReturn(List.of(new ModerationRules.Rule(2, "domain", "example.com")));
        Message message = new Message();
        message.setChat(new Chat(GROUP, "supergroup"));
        message.setFrom(new User(50L, "Member", false));
        message.setMessageId(90);
        message.setCaption("欢迎访问 https://sub.example.com/ad");

        Update update = new Update();
        update.setMessage(message);
        assertFalse(rules.check(sender, update));
        verifyNoInteractions(sender);
        assertTrue(status.describe(Long.toString(GROUP)).contains("观察命中"));

        when(sender.execute(any(DeleteMessage.class))).thenReturn(true);
        assertTrue(rules.check(sender, update));
        verify(sender).execute(new DeleteMessage(Long.toString(GROUP), 90));
        assertTrue(status.describe(Long.toString(GROUP)).contains("已删除违规消息"));
    }

    @Test
    void rulesMatchNormalizedPhrasesAndRespectHostAndAccountBoundaries() {
        List<ModerationRules.Rule> rules = List.of(
                new ModerationRules.Rule(1, "domain", "example.com"),
                new ModerationRules.Rule(2, "allowdomain", "docs.example.com"),
                new ModerationRules.Rule(3, "account", "@promobot"),
                new ModerationRules.Rule(4, "phrase", "博彩开户"));
        assertNull(match(rules, "example.com.safe.net https://example.com@safe.net docs.example.com @promobot2"));
        assertTrue(match(rules, "sub.example.com").contains("#1"));
        assertTrue(match(rules, "联系 @ＰＲＯＭＯＢＯＴ").contains("#3"));
        assertTrue(match(rules, "联系 https://t.me/promobot").contains("#3"));
        assertTrue(match(rules, "博\u200B彩开户").contains("#4"));
        assertThrows(IllegalArgumentException.class, () -> ModerationRules.validate("domain", "https://example.com"));
    }

    private String match(List<ModerationRules.Rule> rules, String input) {
        String text = ModerationRules.normalize(input);
        return ModerationRules.firstMatch(rules, text, ModerationRules.domains(text));
    }
}
