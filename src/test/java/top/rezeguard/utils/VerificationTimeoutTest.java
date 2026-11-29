package top.rezeguard.utils;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.TaskScheduler;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class VerificationTimeoutTest {
    @Test
    void oldTimeoutCannotRestrictOrClearACurrentSession() {
        TaskScheduler scheduler = mock(TaskScheduler.class);
        CaptchaManagerCacheMap sessions = spy(new CaptchaManagerCacheMap());
        AbsSender sender = mock(AbsSender.class);
        TimerDelete timer = mock(TimerDelete.class, withSettings().useConstructor().defaultAnswer(CALLS_REAL_METHODS));
        set(timer, "taskScheduler", scheduler);
        set(timer, "captchaManagerCacheMap", sessions);
        sessions.updateUserMapping("42", "-1001", 0, 11);
        timer.deleteMessageNotifyAndRestrictAfterDelay(sender, new SendMessage(), "-1001", 10, 90, 42L, 20);
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(task.capture(), any(Instant.class));
        task.getValue().run();
        verifyNoInteractions(sender);

        sessions.clearMappingsForUser("42", "-1001");
        task.getValue().run();
        verifyNoInteractions(sender);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void ninetySecondTimeoutKeepsSessionWhenRestrictionIsUnconfirmed(boolean transportFailure) throws Exception {
        TaskScheduler scheduler = mock(TaskScheduler.class);
        CaptchaManagerCacheMap sessions = new CaptchaManagerCacheMap();
        top.rezeguard.utils.groupCaptch.CaptchaManager answers = new top.rezeguard.utils.groupCaptch.CaptchaManager();
        AbsSender sender = mock(AbsSender.class);
        TimerDelete timer = new TimerDelete();
        set(timer, "taskScheduler", scheduler);
        set(timer, "captchaManagerCacheMap", sessions);
        set(timer, "captchaManager", answers);
        sessions.updateUserMapping("42", "-1001", 0, 10);
        sessions.updateUserMapping("42", "-1002", 0, 20);
        answers.updateUserMapping("42", "-1001", "answer");
        if (transportFailure) {
            when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember.class)))
                    .thenThrow(new org.telegram.telegrambots.meta.exceptions.TelegramApiException("offline failure"));
        } else {
            when(sender.execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember.class)))
                    .thenReturn(false);
        }
        org.telegram.telegrambots.meta.api.objects.Message notice = new org.telegram.telegrambots.meta.api.objects.Message();
        notice.setMessageId(99);
        lenient().when(sender.execute(any(SendMessage.class))).thenReturn(notice);
        timer.deleteMessageNotifyAndRestrictAfterDelay(sender, new SendMessage(), "-1001", 10, 90, 42L, 20);
        ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
        ArgumentCaptor<Instant> deadline = ArgumentCaptor.forClass(Instant.class);
        verify(scheduler).schedule(task.capture(), deadline.capture());
        org.junit.jupiter.api.Assertions.assertTrue(deadline.getValue().isAfter(Instant.now().plusSeconds(85)));
        task.getValue().run();
        org.junit.jupiter.api.Assertions.assertEquals(10, sessions.getMessageIdForUser("42", "-1001"));
        org.junit.jupiter.api.Assertions.assertEquals(20, sessions.getMessageIdForUser("42", "-1002"));
        verify(sender, never()).execute(any(SendMessage.class));
        verify(scheduler, times(2)).schedule(any(Runnable.class), any(Instant.class));
        ArgumentCaptor<Runnable> retries = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler, times(2)).schedule(retries.capture(), any(Instant.class));
        doReturn(true).when(sender).execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember.class));
        retries.getAllValues().get(1).run();
        org.junit.jupiter.api.Assertions.assertNull(sessions.getMessageIdForUser("42", "-1001"));
        org.junit.jupiter.api.Assertions.assertEquals(20, sessions.getMessageIdForUser("42", "-1002"));
        verify(sender).execute(any(SendMessage.class));
        clearInvocations(sender);
        retries.getAllValues().get(1).run();
        verifyNoInteractions(sender);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void persistentFailureStopsAfterThreeRetriesWithoutDiscardingSession(boolean exception) throws Exception {
        TaskScheduler scheduler = mock(TaskScheduler.class);
        java.util.List<Runnable> jobs = new java.util.ArrayList<>();
        java.util.List<Instant> deadlines = new java.util.ArrayList<>();
        doAnswer(call -> { jobs.add(call.getArgument(0)); deadlines.add(call.getArgument(1)); return null; })
                .when(scheduler).schedule(any(Runnable.class), any(Instant.class));
        CaptchaManagerCacheMap sessions = new CaptchaManagerCacheMap();
        top.rezeguard.utils.groupCaptch.CaptchaManager answers = new top.rezeguard.utils.groupCaptch.CaptchaManager();
        sessions.updateUserMapping("42", "-1001", 0, 10);
        answers.updateUserMapping("42", "-1001", "answer");
        AbsSender sender = mock(AbsSender.class);
        if (exception) doThrow(new org.telegram.telegrambots.meta.exceptions.TelegramApiException("permission denied"))
                .when(sender).execute(any(org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember.class));
        TimerDelete timer = new TimerDelete();
        set(timer, "taskScheduler", scheduler);
        set(timer, "captchaManagerCacheMap", sessions);
        set(timer, "captchaManager", answers);
        Instant initialStart = Instant.now();
        timer.deleteMessageNotifyAndRestrictAfterDelay(sender, new SendMessage(), "-1001", 10, 90, 42L, 20);
        assertDelay(deadlines.get(0), initialStart, 90);
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(TimerDelete.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logs = new ch.qos.logback.core.read.ListAppender<>();
        logs.start(); logger.addAppender(logs);
        try {
            int[] backoff = {15, 30, 60};
            for (int i = 0; i < 4; i++) {
                Instant start = Instant.now();
                jobs.get(i).run();
                if (i < backoff.length) assertDelay(deadlines.get(i + 1), start, backoff[i]);
            }
            org.junit.jupiter.api.Assertions.assertEquals(1, logs.list.size());
            String text = logs.list.get(0).getFormattedMessage();
            org.junit.jupiter.api.Assertions.assertTrue(text.contains("exhausted") && text.contains("-1001") && text.contains("42") && text.contains("10"));
            org.junit.jupiter.api.Assertions.assertFalse(text.contains("answer") || text.contains("permission denied"));
            org.junit.jupiter.api.Assertions.assertNull(logs.list.get(0).getThrowableProxy());
        } finally { logger.detachAppender(logs); logs.stop(); }
        org.junit.jupiter.api.Assertions.assertEquals(4, jobs.size());
        org.junit.jupiter.api.Assertions.assertTrue(deadlines.get(2).isAfter(deadlines.get(1).plusSeconds(10)));
        org.junit.jupiter.api.Assertions.assertTrue(deadlines.get(3).isAfter(deadlines.get(2).plusSeconds(20)));
        org.junit.jupiter.api.Assertions.assertEquals(10, sessions.getMessageIdForUser("42", "-1001"));
        org.junit.jupiter.api.Assertions.assertEquals("answer", answers.getAnswerForUser("42"));
        verify(sender, never()).execute(any(SendMessage.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void queuedRetryDoesNotPunishPassedOrReplacedSession(boolean replaced) throws Exception {
        TaskScheduler scheduler = mock(TaskScheduler.class);
        CaptchaManagerCacheMap sessions = new CaptchaManagerCacheMap();
        AbsSender sender = mock(AbsSender.class);
        TimerDelete timer = new TimerDelete();
        set(timer, "taskScheduler", scheduler);
        set(timer, "captchaManagerCacheMap", sessions);
        sessions.updateUserMapping("42", "-1001", 0, 10);
        timer.deleteMessageNotifyAndRestrictAfterDelay(sender, new SendMessage(), "-1001", 10, 90, 42L, 20);
        ArgumentCaptor<Runnable> jobs = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(jobs.capture(), any(Instant.class));
        jobs.getValue().run();
        verify(scheduler, times(2)).schedule(jobs.capture(), any(Instant.class));
        if (replaced) sessions.updateUserMapping("42", "-1001", 0, 11);
        else sessions.clearMappingsForUser("42", "-1001");
        clearInvocations(sender, scheduler);
        jobs.getValue().run();
        verifyNoInteractions(sender, scheduler);
        org.junit.jupiter.api.Assertions.assertEquals(replaced ? 11 : null, sessions.getMessageIdForUser("42", "-1001"));
    }

    private static void assertDelay(Instant deadline, Instant start, int seconds) {
        org.junit.jupiter.api.Assertions.assertFalse(deadline.isBefore(start.plusSeconds(seconds)));
        org.junit.jupiter.api.Assertions.assertFalse(deadline.isAfter(Instant.now().plusSeconds(seconds)));
    }

    private void set(TimerDelete timer, String field, Object value) {
        try {
            java.lang.reflect.Field target = TimerDelete.class.getDeclaredField(field);
            target.setAccessible(true);
            target.set(timer, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
