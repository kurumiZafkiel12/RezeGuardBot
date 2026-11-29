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
