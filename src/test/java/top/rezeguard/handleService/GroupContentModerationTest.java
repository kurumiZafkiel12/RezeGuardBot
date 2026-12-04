package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Document;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.stickers.Sticker;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.groupCaptch.BanOrUnBan;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GroupContentModerationTest {
    private final GroupControlStore store = mock(GroupControlStore.class);
    private final GroupGuardPolicyService trusted = mock(GroupGuardPolicyService.class);
    private final CheckUser users = mock(CheckUser.class);
    private final BanOrUnBan bans = mock(BanOrUnBan.class);
    private final ModerationDryRun dryRun = mock(ModerationDryRun.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final AbsSender sender = mock(AbsSender.class);
    private final GroupContentModeration service = new GroupContentModeration(store, trusted, users, bans, dryRun, audit, redis);

    @Test
    void normalizesAFileExtensionWithoutTreatingMimeOrWordsAsMalware() {
        assertEquals("exe", GroupContentModeration.executableExtension("setup.ＥＸＥ. "));
        assertEquals("apk", GroupContentModeration.executableExtension("installer.apk"));
        assertEquals("scr", GroupContentModeration.executableExtension("test.SCR"));
        assertNull(GroupContentModeration.executableExtension("manual-exe.pdf"));
    }

    @Test
    void onlyBansAfterConfirmedDeletionAndExemptsTrustedAndLiveAdmins() throws Exception {
        Update update = update(9);
        Document document = new Document();
        document.setFileName("setup.exe");
        update.getMessage().setDocument(document);
        when(store.get("-1001")).thenReturn(new GroupControlStore.Settings("ban", 0, 0));
        when(trusted.isTrusted("-1001", 42L)).thenReturn(true, false, false, false);
        when(users.isLiveGroupAdministrator(sender, "-1001", 42L)).thenReturn(true, false, false);
        when(sender.execute(new DeleteMessage("-1001", 9))).thenReturn(false, true);
        when(bans.banUserById(sender, 42L, "-1001", 0L)).thenReturn(true);

        assertFalse(service.enforceAttachments(sender, update));
        assertFalse(service.enforceAttachments(sender, update));
        assertFalse(service.enforceAttachments(sender, update));
        verifyNoInteractions(bans, audit);
        assertTrue(service.enforceAttachments(sender, update));
        verify(bans).banUserById(sender, 42L, "-1001", 0L);
        verify(audit).record("-1001", "42", "UNSAFE_FILE_BAN", "高危附件后缀 .exe", null, 9);
    }

    @Test
    void stickerListUsesGroupAndSetNameAndNeverBansSender() throws Exception {
        Update update = update(11);
        Sticker sticker = new Sticker();
        sticker.setSetName("AdsPack_By_RezeBot");
        update.getMessage().setSticker(sticker);
        when(store.hasSticker("-1001", "adspack_by_rezebot")).thenReturn(false, true);
        when(sender.execute(new DeleteMessage("-1001", 11))).thenReturn(true);
        assertFalse(service.enforceAttachments(sender, update));
        assertTrue(service.enforceAttachments(sender, update));
        verifyNoInteractions(bans);
        verify(audit).record("-1001", "42", "STICKER_SET_DELETE", "拦截贴纸包 adspack_by_rezebot", null, 11);
    }

    @Test
    @SuppressWarnings("unchecked")
    void slowModeIsGroupScopedAndAnAlbumCountsOnce() throws Exception {
        Update album = update(20);
        album.getMessage().setMediaGroupId("album");
        Update otherPart = update(21);
        otherPart.getMessage().setMediaGroupId("album");
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(store.get("-1001")).thenReturn(new GroupControlStore.Settings("off", 10, 3));
        String key = "reze:slow:-1001:42:live:3";
        when(values.setIfAbsent(key, "a:album", Duration.ofSeconds(10))).thenReturn(true, false);
        when(values.setIfAbsent(key, "m:22", Duration.ofSeconds(10))).thenReturn(false);
        when(values.get(key)).thenReturn("a:album");
        when(sender.execute(new DeleteMessage("-1001", 22))).thenReturn(true);

        assertFalse(service.enforceSlowMode(sender, album));
        assertFalse(service.enforceSlowMode(sender, otherPart));
        verifyNoInteractions(sender);
        assertTrue(service.enforceSlowMode(sender, update(22)));
        verify(sender).execute(new DeleteMessage("-1001", 22));
    }

    private Update update(int id) {
        Update update = new Update();
        Message message = new Message();
        message.setMessageId(id);
        message.setChat(new Chat(-1001L, "supergroup"));
        message.setFrom(new User(42L, "Member", false));
        update.setMessage(message);
        return update;
    }
}
