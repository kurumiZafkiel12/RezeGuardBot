package top.rezeguard.utils.aiMessageCheck;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.TaskScheduler;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.PhotoSize;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.handleService.AiRateLimiter;
import top.rezeguard.handleService.MultimodalAiService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.CheckUser;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiAuditBatchTest {
    @Test
    void albumUsesOneBatchAndTriesBothPicturesEvenIfOneDownloadFails() throws Exception {
        GroupInfoService groups = mock(GroupInfoService.class);
        BotRecordService records = mock(BotRecordService.class);
        AiCheckMessage text = mock(AiCheckMessage.class);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        AbsSender sender = mock(AbsSender.class);
        AuditStatus status = new AuditStatus();
        GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();
        group.setAiflag("open");
        when(groups.selAllByGroupId("-1001")).thenReturn(group);
        when(records.selBotRecordByGidAndUid("-1001", "42")).thenReturn(new BotRecord());
        when(sender.execute(any(GetFile.class))).thenThrow(new TelegramApiException("file unavailable"));
        AiCheckMedia queue = new AiCheckMedia(groups, records, mock(MultimodalAiService.class), text,
                mock(CheckUser.class), new AiRateLimiter(), scheduler, status, Runnable::run);

        queue.enqueue(sender, photoUpdate(12));
        queue.enqueue(sender, photoUpdate(11));
        ArgumentCaptor<Runnable> pending = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(pending.capture(), any(Instant.class));
        Thread.sleep(700);
        pending.getValue().run();

        verify(text).violationGate(eq(sender), eq("-1001"), eq("42"), eq("Member"),
                eq(Arrays.asList(11, 12)), any(BotRecord.class), eq("media"));
        verify(sender, times(2)).execute(any(GetFile.class));
        assertTrue(status.describe("-1001").contains("媒体获取失败：2"));
    }

    @Test
    void textBudgetRetainsContextFromLaterMessages() {
        assertEquals("abcd\nlink", AiCheckMedia.combineContent(Arrays.asList("abcdefgh", "link"), 9));
    }

    @Test
    void classifiesTelegramDeletionFailureWithoutExposingRawErrors() {
        assertEquals(AuditStatus.Outcome.DELETE_FORBIDDEN,
                AiCheckMessage.deletionFailure(400, "Bad Request: not enough rights to delete messages"));
        assertEquals(AuditStatus.Outcome.DELETE_MISSING,
                AiCheckMessage.deletionFailure(400, "Bad Request: message to delete not found"));
        assertEquals(AuditStatus.Outcome.DELETE_RATE_LIMIT, AiCheckMessage.deletionFailure(429, ""));
    }

    private Update photoUpdate(int number) {
        PhotoSize photo = new PhotoSize();
        photo.setFileId("photo-" + number);
        Message message = new Message();
        message.setMessageId(number);
        message.setMediaGroupId("album");
        message.setChat(new Chat(-1001L, "supergroup"));
        message.setFrom(new User(42L, "Member", false));
        message.setPhoto(Collections.singletonList(photo));
        Update update = new Update();
        update.setMessage(message);
        return update;
    }
}