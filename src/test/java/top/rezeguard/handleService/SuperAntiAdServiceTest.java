package top.rezeguard.handleService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.ExternalReplyInfo;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.MessageEntity;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.stories.Story;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SuperAntiAdServiceTest {

    @Mock JdbcTemplate db;
    @Mock AuditLogService audit;
    @Mock BotRecordService botRecordService;
    @Mock CheckUser checkUser;
    @Mock TimerDelete timerDelete;
    @Mock RestrictOrUnrestrictUser restrictUser;
    @Mock GroupGuardPolicyService guardPolicy;
    @Mock AdminModerationCommands adminCommands;
    @Mock AbsSender sender;

    private SuperAntiAdService newService() {
        return new SuperAntiAdService(db, audit, botRecordService, checkUser, timerDelete, restrictUser, guardPolicy, adminCommands);
    }

    @Test
    void detectsHiddenTextLinkCustomEmojiExternalReplyAndStory() {
        SuperAntiAdService service = newService();
        SuperAntiAdService.AntiAdPolicy allOn = new SuperAntiAdService.AntiAdPolicy(
                true, true, true, true, true, false, false, "delete");

        // 1. text_link
        Message m1 = baseMessage(101, "点这里领福利");
        MessageEntity linkEntity = new MessageEntity();
        linkEntity.setType("text_link");
        linkEntity.setOffset(0);
        linkEntity.setLength(3);
        linkEntity.setUrl("https://ad.example");
        m1.setEntities(List.of(linkEntity));
        assertNotNull(service.inspectMessage(m1, allOn, "-1001", m1.getFrom(), false));

        // 2. dense custom_emoji (>=5)
        Message m2 = baseMessage(102, "😀😀😀😀😀");
        List<MessageEntity> emojis = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            MessageEntity e = new MessageEntity();
            e.setType("custom_emoji");
            e.setOffset(i);
            e.setLength(1);
            emojis.add(e);
        }
        m2.setEntities(emojis);
        assertNotNull(service.inspectMessage(m2, allOn, "-1001", m2.getFrom(), false));

        // 3. via_bot
        Message m3 = baseMessage(103, "inline promo");
        m3.setViaBot(new User(999L, "PromoBot", true));
        assertNotNull(service.inspectMessage(m3, allOn, "-1001", m3.getFrom(), false));

        // 4. external_reply
        Message m4 = baseMessage(104, "reply from outside");
        ExternalReplyInfo external = new ExternalReplyInfo();
        external.setChat(new Chat(-1002L, "supergroup"));
        m4.setExternalReplyInfo(external);
        assertNotNull(service.inspectMessage(m4, allOn, "-1001", m4.getFrom(), false));
        external.setChat(m4.getChat());
        assertNull(service.inspectMessage(m4, allOn, "-1001", m4.getFrom(), false));

        // 5. story
        Message m5 = baseMessage(105, "");
        m5.setStory(new Story());
        assertNotNull(service.inspectMessage(m5, allOn, "-1001", m5.getFrom(), false));
    }

    @Test
    void urlInlineKeyboardTriggersHighSeverityMuteAndSkipsTrustedUsers() throws Exception {
        SuperAntiAdService service = newService();
        SuperAntiAdService.AntiAdPolicy policy = new SuperAntiAdService.AntiAdPolicy(
                true, true, true, true, true, true, false, "delete");
        when(db.query(contains("group_antiad_policy"), any(RowMapper.class), eq(-1001L))).thenReturn(List.of(policy));
        when(checkUser.isGroupAdmin(eq(sender), any(Update.class))).thenReturn(false);

        Message ad = baseMessage(200, "限时优惠");
        InlineKeyboardButton btn = InlineKeyboardButton.builder().text("立即进入").url("https://promo.test").build();
        ad.setReplyMarkup(new InlineKeyboardMarkup(List.of(List.of(btn))));
        Update update = new Update();
        update.setMessage(ad);

        // Trusted user is exempted
        when(guardPolicy.isTrusted("-1001", 42L)).thenReturn(true);
        assertFalse(service.checkAndEnforce(sender, update));
        verifyNoInteractions(sender, restrictUser);

        when(sender.execute(any(DeleteMessage.class))).thenReturn(true);
        when(restrictUser.restrictUser(sender, 42L, "-1001", 3600L)).thenReturn(true);
        // Regular user gets deleted + muted 1h (high severity)
        when(guardPolicy.isTrusted("-1001", 42L)).thenReturn(false);
        assertTrue(service.checkAndEnforce(sender, update));
        verify(sender).execute(new DeleteMessage("-1001", 200));
        verify(restrictUser).restrictUser(sender, 42L, "-1001", 3600L);
        verify(audit).record(eq("-1001"), eq("42"), eq("ANTIAD_MUTE"), contains("内联广告按钮"), isNull(), eq(200));
    }

    @Test
    void sharedProfileBlacklistAndWarnLadderIntegration() throws Exception {
        SuperAntiAdService service = newService();
        SuperAntiAdService.AntiAdPolicy warnPolicy = new SuperAntiAdService.AntiAdPolicy(
                true, true, true, true, true, true, true, "warn");
        when(db.query(contains("group_antiad_policy"), any(RowMapper.class), eq(-1001L))).thenReturn(List.of(warnPolicy));
        when(db.query(contains("shared_ad_signatures"), any(RowMapper.class))).thenReturn(List.of(
                new SuperAntiAdService.SharedSignature(7L, "profile", "兼职带单", 1)));
        when(checkUser.isGroupAdmin(eq(sender), any(Update.class))).thenReturn(false);
        when(guardPolicy.isTrusted("-1001", 42L)).thenReturn(false);
        when(adminCommands.recordAutomatedWarning(eq(sender), eq("-1001"), eq(42L), anyString(), eq(301)))
                .thenReturn("记警告(1/3)");

        when(sender.execute(any(DeleteMessage.class))).thenReturn(true);
        Message msg = baseMessage(301, "大家好");
        msg.getFrom().setFirstName("免費兼職帶單客服");
        Update update = new Update();
        update.setMessage(msg);

        assertTrue(service.checkAndEnforce(sender, update));
        verify(sender).execute(new DeleteMessage("-1001", 301));
        verify(adminCommands).recordAutomatedWarning(eq(sender), eq("-1001"), eq(42L), contains("共享广告特征库 #7"), eq(301));
        verify(audit).record(eq("-1001"), eq("42"), eq("ANTIAD_WARN"), contains("记警告(1/3)"), isNull(), eq(301));
    }

    @Test
    void sharedLibraryWritesRequireAnEditorAndMatchingDoesNotUseTheMenuLimit() {
        SuperAntiAdService service = newService();
        assertFalse(SuperAntiAdService.AntiAdPolicy.defaults().useSharedBlacklist);
        assertThrows(IllegalArgumentException.class, () -> service.addSharedSignature("phrase", "测试词", 1, 123));
        assertThrows(IllegalArgumentException.class, () -> service.removeSharedSignature(1, 123));
        verifyNoInteractions(db);

        when(db.query(contains("ORDER BY level DESC, id DESC"), any(RowMapper.class)))
                .thenReturn(List.of(new SuperAntiAdService.SharedSignature(1L, "phrase", "测试共享规则", 1)));
        SuperAntiAdService.AntiAdPolicy enabled = new SuperAntiAdService.AntiAdPolicy(
                true, false, false, false, false, false, true, "delete");
        Message msg = baseMessage(399, "这里命中测试共享规则");
        assertNotNull(service.inspectMessage(msg, enabled, "-1001", msg.getFrom(), false));
        assertNotNull(service.inspectMessage(msg, enabled, "-1001", msg.getFrom(), false));
        verify(db, times(1)).query(contains("ORDER BY level DESC, id DESC"), any(RowMapper.class));
    }

    @Test
    void catchesPureTextSolicitationAndSameUserRepeatSpam() {
        SuperAntiAdService service = newService();
        SuperAntiAdService.AntiAdPolicy policy = new SuperAntiAdService.AntiAdPolicy(
                true, true, true, true, true, false, false, "delete");

        // Pure text solicitation bait from real test group screenshot
        assertTrue(SuperAntiAdService.matchesSolicitationIntent("进我主页收款100+"));
        assertTrue(SuperAntiAdService.matchesSolicitationIntent("私聊我日结兼职"));
        assertFalse(SuperAntiAdService.matchesSolicitationIntent("今天天气真不错"));

        Message bait = baseMessage(401, "进我主页收款100+");
        assertNotNull(service.inspectMessage(bait, policy, "-1001", bait.getFrom(), false));

        // Same user repeating identical message within 90s
        Message first = baseMessage(402, "普通消息重复刷屏测试");
        Message second = baseMessage(403, "普通消息重复刷屏测试");
        assertNull(service.inspectMessage(first, policy, "-1001", first.getFrom(), false));
        assertNotNull(service.inspectMessage(second, policy, "-1001", second.getFrom(), false));
    }

    @Test
    void existingMemberForwardIsNotMisclassifiedAsNewAccountAd() {
        SuperAntiAdService service = newService();
        SuperAntiAdService.AntiAdPolicy policy = new SuperAntiAdService.AntiAdPolicy(
                true, true, true, true, true, true, false, "delete");

        // 1. Existing member with no join record -> must NOT be deleted when forwarding
        when(botRecordService.selBotRecordByGidAndUid("-1001", "42")).thenReturn(null);
        Message fwd = baseMessage(501, "分享一条正常动态");
        fwd.setForwardDate(1700000000);
        assertNull(service.inspectMessage(fwd, policy, "-1001", fwd.getFrom(), false));

        // 2. Brand-new member (joined 30s ago in Unix seconds) with normalCount=0 -> caught
        top.rezeguard.entity.BotRecord newcomer = new top.rezeguard.entity.BotRecord();
        newcomer.setJointimestamp(String.valueOf((System.currentTimeMillis() / 1000L) - 30));
        newcomer.setNormalcount(0);
        when(botRecordService.selBotRecordByGidAndUid("-1001", "42")).thenReturn(newcomer);
        assertNotNull(service.inspectMessage(fwd, policy, "-1001", fwd.getFrom(), false));
    }

    private Message baseMessage(int msgId, String text) {
        Message msg = new Message();
        msg.setChat(new Chat(-1001L, "supergroup"));
        msg.setFrom(new User(42L, "NormalUser", false));
        msg.setMessageId(msgId);
        msg.setText(text);
        return msg;
    }
}
