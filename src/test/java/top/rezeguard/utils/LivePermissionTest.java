package top.rezeguard.utils;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberMember;
import org.telegram.telegrambots.meta.bots.AbsSender;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LivePermissionTest {
    @Test
    void sensitiveActionsUseCurrentSpecificRights() throws Exception {
        AbsSender sender = mock(AbsSender.class);
        ChatMemberAdministrator admin = new ChatMemberAdministrator();
        admin.setCanRestrictMembers(true);
        admin.setCanDeleteMessages(false);
        when(sender.execute(any(GetChatMember.class))).thenReturn(admin, admin, new ChatMemberMember());
        CheckUser checkUser = new CheckUser();
        assertTrue(checkUser.hasLivePermission(sender, "-1001", 123, CheckUser.Permission.RESTRICT_MEMBERS));
        assertFalse(checkUser.hasLivePermission(sender, "-1001", 123, CheckUser.Permission.DELETE_MESSAGES));
        assertFalse(checkUser.hasLivePermission(sender, "-1001", 123, CheckUser.Permission.RESTRICT_MEMBERS));
        verify(sender, times(3)).execute(any(GetChatMember.class));
    }
}
