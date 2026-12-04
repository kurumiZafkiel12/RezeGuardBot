package top.rezeguard.handleService;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.methods.groupadministration.SetChatPermissions;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.ChatPermissions;
import org.telegram.telegrambots.meta.bots.AbsSender;

import java.sql.ResultSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GroupChatLockTest {
    @Test
    void unlockRestoresTheSnapshotAndRefusesToOverwriteManualChanges() throws Exception {
        JdbcTemplate db = mock(JdbcTemplate.class);
        AbsSender sender = mock(AbsSender.class);
        GroupChatLock controls = new GroupChatLock(db, new ObjectMapper());
        AtomicReference<String> previous = new AtomicReference<>();
        AtomicReference<String> state = new AtomicReference<>();
        when(db.query(contains("previous_permissions,state"), any(RowMapper.class), eq(-1001L))).thenAnswer(call -> {
            if (previous.get() == null) return List.of();
            ResultSet rs = mock(ResultSet.class);
            when(rs.getString(1)).thenReturn(previous.get());
            when(rs.getString(2)).thenReturn(state.get());
            return List.of(call.<RowMapper<?>>getArgument(1).mapRow(rs, 0));
        });
        when(db.update(startsWith("INSERT IGNORE"), eq(-1001L), anyString())).thenAnswer(call -> {
            previous.set(call.getArgument(2));
            state.set("locking");
            return 1;
        });
        when(db.update("UPDATE group_p0_chat_lock SET state='locked' WHERE group_id=? AND state='locking'", -1001L))
                .thenAnswer(call -> { state.set("locked"); return 1; });
        when(db.update("DELETE FROM group_p0_chat_lock WHERE group_id=? AND state='unlocking'", -1001L))
                .thenAnswer(call -> { previous.set(null); return 1; });
        ChatPermissions initial = ChatPermissions.builder().canSendMessages(true).canSendPhotos(false)
                .canSendDocuments(true).canInviteUsers(true).build();
        AtomicReference<ChatPermissions> current = new AtomicReference<>(initial);
        when(sender.execute(any(GetChat.class))).thenAnswer(call -> {
            Chat chat = new Chat(-1001L, "supergroup");
            chat.setPermissions(current.get());
            return chat;
        });
        when(sender.execute(any(SetChatPermissions.class))).thenAnswer(call -> {
            current.set(call.<SetChatPermissions>getArgument(0).getPermissions());
            return true;
        });

        assertTrue(controls.change(sender, "-1001", true).changed);
        ChatPermissions locked = current.get();
        assertEquals(Boolean.FALSE, locked.getCanSendMessages());
        assertEquals(Boolean.TRUE, locked.getCanInviteUsers());
        current.set(ChatPermissions.builder().canSendAudios(true).canInviteUsers(true).build());
        assertFalse(controls.change(sender, "-1001", false).changed);
        verify(sender, times(1)).execute(any(SetChatPermissions.class));

        current.set(locked);
        assertTrue(controls.change(sender, "-1001", false).changed);
        assertEquals(Boolean.TRUE, current.get().getCanSendDocuments());
        assertEquals(Boolean.FALSE, current.get().getCanSendPhotos());
        assertNull(previous.get());
    }
}
