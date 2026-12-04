package top.rezeguard.utils.groupCaptch;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberLeft;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.utils.TimerDelete;

@Component
public class AdminAllow {
    @Autowired
    private RestrictOrUnrestrictUser restrictOrUnrestrictUser;

    @Autowired
    private BanOrUnBan banOrUnBan;

    @Autowired
    private TimerDelete timerDelete;

    @Autowired
    private CaptchaManager captchaManager;

    @Autowired
    private CaptchaManagerCacheMap captchaManagerCacheMap;

    public void allow(AbsSender sender, Long userId, String chatId, Integer messageId, AnswerCallbackQuery answer, boolean haveAnswer) throws TelegramApiException {
        String user = userId.toString();
        synchronized (captchaManagerCacheMap.lock(user, chatId)) {
            boolean unrestricted = restrictOrUnrestrictUser.unrestrictUser(sender, userId, chatId);
            if (!unrestricted && !isAlreadyUnrestricted(sender, chatId, userId)) {
                answer.setText("暂时无法解除限制，请重试。");
                sender.execute(answer);
                return;
            }
            captchaManager.clearMappingsForUser(user, chatId);
            captchaManagerCacheMap.clearMappingsForUser(user, chatId);
            answer.setText(unrestricted ? "用户已被手动解禁" : "该成员当前未受限制，已清理验证消息");
            timerDelete.deleteByMessageIdImmediately(sender, chatId, messageId);
        }
        sender.execute(answer);
    }

    private boolean isAlreadyUnrestricted(AbsSender sender, String chatId, Long userId) {
        try {
            ChatMember member = sender.execute(GetChatMember.builder().chatId(chatId).userId(userId).build());
            return member instanceof ChatMemberOwner
                    || member instanceof ChatMemberAdministrator
                    || member instanceof ChatMemberMember
                    || member instanceof ChatMemberLeft;
        } catch (TelegramApiException e) {
            return false;
        }
    }

    public void allowUnBan(AbsSender sender, Long userId, String chatId, Integer messageId, AnswerCallbackQuery answer) throws TelegramApiException {
        banOrUnBan.unBanUserById(sender, userId, chatId);
        answer.setText("用户已被手动解封");
        timerDelete.deleteByMessageIdImmediately(sender, chatId, messageId);
        captchaManagerCacheMap.clearMappingsForUser(userId.toString(), chatId);
        sender.execute(answer);
    }
}