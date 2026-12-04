package top.rezeguard.bot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.handleService.*;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.groupCaptch.ClearOtherInfo;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EditedMessageRoutingTest {
    @Mock private AbsSender sender;
    @Mock private ThreadPoolTaskExecutor threadPoolTaskExecutor;
    @Mock private GroupInfoService groupInfoService;
    @Mock private GroupContentModeration groupContentModeration;
    @Mock private top.rezeguard.handleService.GovernanceContent governanceContent;
    @Mock private GroupGuardPolicyService groupGuardPolicyService;
    @Mock private SuperAntiAdService superAntiAdService;
    @Mock private QuickModerationCommands quickModerationCommands;
    @Mock private AdminModerationCommands adminModerationCommands;
    @Mock private AntiFloodService antiFloodService;
    @Mock private ModerationRules moderationRules;
    @Mock private ClearOtherInfo clearOtherInfo;
    @InjectMocks private CommonFunction common;

    @Test
    void editsUseSameAdAndKeywordRulesWithoutReplayingGroupCommands() throws Exception {
        synchronous();
        Update update = new Update();
        update.setEditedMessage(message("/ban 42"));
        when(moderationRules.check(sender, update)).thenReturn(true);
        common.mainFunc(sender, update);

        assertSame(update.getEditedMessage(), update.getMessage());
        verify(groupContentModeration).enforceAttachments(sender, update);
        verify(superAntiAdService).checkAndEnforce(sender, update);
        verify(moderationRules).check(sender, update);
        verifyNoInteractions(quickModerationCommands, adminModerationCommands, antiFloodService);
    }

    @Test
    void serviceNoticesAreHandledBeforeMemberModeration() throws Exception {
        synchronous();
        Update update = new Update();
        Message notice = message(null);
        notice.setNewChatTitle("Renamed");
        update.setMessage(notice);
        common.mainFunc(sender, update);

        verify(clearOtherInfo).clearAdviceInfo(sender, update);
        verifyNoInteractions(quickModerationCommands, antiFloodService, groupContentModeration);
    }

    private void synchronous() {
        doAnswer(call -> { call.<Runnable>getArgument(0).run(); return null; })
                .when(threadPoolTaskExecutor).execute(any(Runnable.class));
    }

    private Message message(String text) {
        Message message = new Message();
        message.setChat(new Chat(-1001L, "supergroup"));
        message.setFrom(new User(42L, "Member", false));
        message.setMessageId(18);
        message.setText(text);
        return message;
    }
}
