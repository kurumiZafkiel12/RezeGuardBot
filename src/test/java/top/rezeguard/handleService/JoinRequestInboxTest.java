package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.telegram.telegrambots.meta.api.methods.groupadministration.ApproveChatJoinRequest;
import org.telegram.telegrambots.meta.api.methods.groupadministration.DeclineChatJoinRequest;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.ChatInviteLink;
import org.telegram.telegrambots.meta.api.objects.ChatJoinRequest;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.utils.CheckUser;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class JoinRequestInboxTest {
    private static final long GROUP = -1001L;
    private static final long ACTOR = 9L;
    private static final long USER = 42L;
    private static final long ID = JoinRequestInbox.revision(1765000000, 98);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final CheckUser rights = mock(CheckUser.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final AbsSender sender = mock(AbsSender.class);
    private final JoinRequestInbox inbox = new JoinRequestInbox(db, rights, audit) {
        @Override Long botId() { return 1234L; }
    };

    @Test
    void storesOnlyNecessaryMetadataAndProtectsCurrentRevision() {
        ChatJoinRequest event = new ChatJoinRequest();
        event.setChat(new Chat(GROUP, "supergroup"));
        event.setUser(new User(USER, "申请人", false));
        event.setDate(1765000000);
        event.setBio("不应保存的个人简介");
        event.setUserChatId(889L);
        ChatInviteLink link = new ChatInviteLink();
        link.setName("测试入口");
        link.setInviteLink("https://t.me/+example");
        event.setInviteLink(link);

        inbox.record(event, 98);
        verify(db).update(contains("request_id=GREATEST(request_id,VALUES(request_id))"),
                eq(GROUP), eq(USER), eq(ID), eq(1765000000), eq("申请人"), eq("测试入口"), anyLong());
        assertTrue(JoinRequestInbox.revision(1765000000, 99) > ID);
        assertTrue(JoinRequestInbox.revision(1765000001, 1) > ID);
    }

    @Test
    void verifiesActorAndBotInvitePermissions() {
        String group = Long.toString(GROUP);
        when(rights.hasLivePermission(sender, group, ACTOR, CheckUser.Permission.INVITE_USERS))
                .thenReturn(false, true, true);
        when(rights.hasLivePermission(sender, group, 1234L, CheckUser.Permission.INVITE_USERS))
                .thenReturn(false, true);
        assertTrue(inbox.permissionIssue(sender, GROUP, ACTOR).contains("当前账号"));
        assertTrue(inbox.permissionIssue(sender, GROUP, ACTOR).contains("Reze"));
        assertNull(inbox.permissionIssue(sender, GROUP, ACTOR));
        verifyNoInteractions(db);
    }

    @Test
    void confirmedApprovalIsRecordedAndSecondClickCannotExecute() throws Exception {
        existing("pending");
        claim("approving", 1, 0);
        when(sender.execute(any(ApproveChatJoinRequest.class))).thenReturn(true);
        when(db.update(contains("SET state=?,updated_at=?,lease_until=0"), eq("approved"), anyLong(),
                eq(GROUP), eq(ID), eq("approving"), anyLong())).thenReturn(1);

        assertEquals("已批准", inbox.decide(sender, GROUP, ID, ACTOR, true));
        assertTrue(inbox.decide(sender, GROUP, ID, ACTOR, true).contains("已更新"));
        verify(sender).execute(ApproveChatJoinRequest.builder().chatId("-1001").userId(USER).build());
        verify(audit).record(eq("-1001"), eq("42"), eq("JOIN_REQUEST_DECIDED"), contains("操作者 9"),
                isNull(), isNull());
    }

    @Test
    void ambiguousDeclineRemainsRetryableInTheSameDirection() throws Exception {
        existing("pending");
        claim("declining", 1);
        when(sender.execute(any(DeclineChatJoinRequest.class))).thenThrow(new TelegramApiException("timeout"));
        assertTrue(inbox.decide(sender, GROUP, ID, ACTOR, false).contains("重试同一操作"));
        verify(db).update(contains("SET state=?,updated_at=?,lease_until=0"), eq("declining"), anyLong(),
                eq(GROUP), eq(ID), eq("declining"), anyLong());
        verifyNoInteractions(audit);
        verify(sender, never()).execute(any(ApproveChatJoinRequest.class));
    }

    @Test
    void unknownOrSupersededRevisionCannotTriggerAnyAction() {
        assertTrue(inbox.decide(sender, GROUP, ID, ACTOR, true).contains("已更新"));
        verifyNoInteractions(sender, audit);
    }

    private void existing(String state) {
        when(db.query(contains("WHERE group_id=? AND request_id=?"), any(RowMapper.class), eq(GROUP), eq(ID)))
                .thenReturn(List.of(new JoinRequestInbox.Request(ID, USER, 1765000000L, "申请人", "测试入口",
                        state, null, 0)));
    }

    private void claim(String state, int first, Integer... later) {
        when(db.update(contains("SET state=?,actor=?,updated_at=?,lease_until=?"), eq(state), eq(ACTOR),
                anyLong(), anyLong(), eq(GROUP), eq(ID), eq("pending"), anyLong())).thenReturn(first, later);
    }
}
