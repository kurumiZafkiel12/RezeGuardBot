package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.telegram.telegrambots.meta.api.methods.groupadministration.BanChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember;
import org.telegram.telegrambots.meta.api.methods.groupadministration.UnbanChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.api.objects.stickers.Sticker;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GlobalBanService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.TimerDelete;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QuickModerationCommandsTest {
    private final CheckUser users = mock(CheckUser.class);
    private final GroupControlStore controls = mock(GroupControlStore.class);
    private final GroupChatLock lock = mock(GroupChatLock.class);
    private final GroupGuardPolicyService trust = mock(GroupGuardPolicyService.class);
    private final AdminModerationCommands warnings = mock(AdminModerationCommands.class);
    private final BotRecordService records = mock(BotRecordService.class);
    private final GlobalBanService bans = mock(GlobalBanService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final TimerDelete timer = mock(TimerDelete.class);
    private final AbsSender sender = mock(AbsSender.class);
    private final QuickModerationCommands commands = new QuickModerationCommands(users, controls, lock, trust, warnings,
            records, bans, audit, timer);

    @Test
    void supportsHumanDurationsAndRejectsAccidentalPermanentPunishments() {
        assertEquals(600, QuickModerationCommands.durationSeconds("10m"));
        assertEquals(7200, QuickModerationCommands.durationSeconds("2H"));
        assertEquals(86400, QuickModerationCommands.durationSeconds("1d"));
        assertThrows(IllegalArgumentException.class, () -> QuickModerationCommands.durationSeconds("1s"));
        assertThrows(IllegalArgumentException.class, () -> QuickModerationCommands.durationSeconds("366d"));
        assertThrows(IllegalArgumentException.class, () -> QuickModerationCommands.durationSeconds("9years"));
    }

    @Test
    void replyDmuteConfirmsMuteBeforeRemovingTheOriginal() throws Exception {
        Message command = command("/dmute 10m 广告");
        command.setReplyToMessage(reply());
        when(users.hasLivePermission(sender, command, CheckUser.Permission.RESTRICT_MEMBERS,
                CheckUser.Permission.DELETE_MESSAGES)).thenReturn(true);
        when(sender.execute(any(GetChatMember.class))).thenReturn(new ChatMemberMember());
        when(sender.execute(any(RestrictChatMember.class))).thenReturn(true);
        when(sender.execute(new DeleteMessage("-1001", 40))).thenReturn(true);

        assertTrue(commands.handle(sender, command));
        List<Object> calls = mockingDetails(sender).getInvocations().stream()
                .map(invocation -> invocation.getArgument(0)).collect(Collectors.toList());
        assertEquals(3, calls.size());
        assertTrue(calls.get(0) instanceof GetChatMember);
        RestrictChatMember mute = (RestrictChatMember) calls.get(1);
        assertEquals(new DeleteMessage("-1001", 40), calls.get(2));
        assertEquals(42L, mute.getUserId());
        assertEquals(Boolean.FALSE, mute.getPermissions().getCanSendPhotos());
        assertTrue(mute.getUntilDate() - Instant.now().getEpochSecond() >= 595);
        verify(audit).record("-1001", "42", "ADMIN_MUTE", "操作者 9 · 600 秒禁言 · 广告", null, 40);
    }

    @Test
    void directDeleteAndBanUsesExplicitGroupMessageId() throws Exception {
        Message command = command("/dban 42 2h 56 广告");
        when(users.hasLivePermission(sender, command, CheckUser.Permission.RESTRICT_MEMBERS,
                CheckUser.Permission.DELETE_MESSAGES)).thenReturn(true);
        when(sender.execute(any(GetChatMember.class))).thenReturn(new ChatMemberMember());
        when(sender.execute(any(BanChatMember.class))).thenReturn(true);
        when(sender.execute(new DeleteMessage("-1001", 56))).thenReturn(true);
        assertTrue(commands.handle(sender, command));
        verify(sender).execute(new DeleteMessage("-1001", 56));
        verify(audit).record("-1001", "42", "ADMIN_BAN", "操作者 9 · 7200 秒封禁 · 广告", null, 56);
    }

    @Test
    void directIdKickUnbansOnlyAfterTheConfirmedTemporaryBan() throws Exception {
        Message command = command("/kick 42");
        when(users.hasLivePermission(sender, command, CheckUser.Permission.RESTRICT_MEMBERS)).thenReturn(true);
        when(sender.execute(any(GetChatMember.class))).thenReturn(new ChatMemberMember());
        when(sender.execute(any(BanChatMember.class))).thenReturn(true);
        when(sender.execute(any(UnbanChatMember.class))).thenReturn(true);
        assertTrue(commands.handle(sender, command));
        org.mockito.InOrder order = inOrder(sender);
        order.verify(sender).execute(any(BanChatMember.class));
        ArgumentCaptor<UnbanChatMember> unban = ArgumentCaptor.forClass(UnbanChatMember.class);
        order.verify(sender).execute(unban.capture());
        assertTrue(unban.getValue().getOnlyIfBanned());
    }

    @Test
    void neverSanctionsAnAdministratorTarget() throws Exception {
        Message command = command("/ban 42");
        when(users.hasLivePermission(sender, command, CheckUser.Permission.RESTRICT_MEMBERS)).thenReturn(true);
        when(sender.execute(any(GetChatMember.class))).thenReturn(new ChatMemberOwner());
        assertTrue(commands.handle(sender, command));
        verify(sender, never()).execute(any(BanChatMember.class));
        verifyNoInteractions(audit);
    }

    @Test
    void profileDetailsAreSentPrivately() throws Exception {
        Message command = command("/info 42");
        when(users.hasLivePermission(sender, command, CheckUser.Permission.RESTRICT_MEMBERS)).thenReturn(true);
        BotRecord record = new BotRecord();
        record.setJointimestamp("1765000000");
        record.setFloodcount(3);
        when(records.selBotRecordByGidAndUid("-1001", "42")).thenReturn(record);
        when(warnings.activeWarningCount("-1001", 42)).thenReturn(2);
        when(sender.execute(any(SendMessage.class))).thenReturn(new Message());
        assertTrue(commands.handle(sender, command));
        ArgumentCaptor<SendMessage> privateMessage = ArgumentCaptor.forClass(SendMessage.class);
        verify(sender).execute(privateMessage.capture());
        assertEquals("9", privateMessage.getValue().getChatId());
        assertTrue(privateMessage.getValue().getText().contains("有效警告 2 · 刷屏 3"));
        verify(timer).sendTimedMessage(eq(sender), argThat((Object operation) ->
                operation instanceof SendMessage && !((SendMessage) operation).getText().contains("TG ID")), eq(15));
    }

    @Test
    void stickerCommandsUseOnlyDeletePermissionAndReplySetName() {
        Message command = command("/bansticker");
        Message stickerMessage = reply();
        Sticker sticker = new Sticker();
        sticker.setSetName("Advert_Set");
        stickerMessage.setSticker(sticker);
        command.setReplyToMessage(stickerMessage);
        when(users.hasLivePermission(sender, command, CheckUser.Permission.DELETE_MESSAGES)).thenReturn(true);
        when(controls.setSticker("-1001", "advert_set", true)).thenReturn(true);
        assertTrue(commands.handle(sender, command));
        verify(controls).setSticker("-1001", "advert_set", true);
    }

    private Message command(String text) {
        Message message = new Message();
        message.setChat(new Chat(-1001L, "supergroup"));
        message.setFrom(new User(9L, "Admin", false));
        message.setMessageId(50);
        message.setText(text);
        return message;
    }

    private Message reply() {
        Message message = new Message();
        message.setFrom(new User(42L, "Member", false));
        message.setMessageId(40);
        return message;
    }
}
