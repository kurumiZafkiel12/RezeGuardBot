package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import top.rezeguard.entity.GroupInfo;
import top.rezeguard.utils.SendContent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BotHelperGroupAccessTest {
    @Test
    void permissionLinkRequestsOnlyTheMissingGroupRights() {
        assertEquals("https://t.me/RezeGuardBot?startgroup=start&admin=delete_messages+restrict_members",
                SendContent.permissionSetupUrl("RezeGuardBot", true, true));
        assertEquals("https://t.me/RezeGuardBot?startgroup=start&admin=restrict_members",
                SendContent.permissionSetupUrl("RezeGuardBot", false, true));
    }

    @Test
    void identifiesOnlyExactBoundUserIds() {
        GroupInfo group = new GroupInfo();
        assertFalse(BotHelper.isBound(group, 12L));
        group.setOwnerandanonymousadmins("112|34|56");
        assertFalse(BotHelper.isBound(group, 12L));
        assertTrue(BotHelper.isBound(group, 112L));
        assertTrue(BotHelper.isBound(group, 34L));
        assertTrue(BotHelper.isBound(group, 56L));
    }

    @Test
    void permitsOwnersAndAnonymousAdministratorsOnly() {
        ChatMemberAdministrator admin = mock(ChatMemberAdministrator.class);
        when(admin.getIsAnonymous()).thenReturn(false, true);
        assertTrue(BotHelper.canManage(mock(ChatMemberOwner.class)));
        assertFalse(BotHelper.canManage(admin));
        assertTrue(BotHelper.canManage(admin));
        assertFalse(BotHelper.canManage(null));
    }
}
