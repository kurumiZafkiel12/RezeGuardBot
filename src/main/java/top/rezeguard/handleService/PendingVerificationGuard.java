package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.ParseMode;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

/**
 * 未完成入群验证的发言拦截(渐进式验证策略:
 * 用户有待验证会话却在群里发言 → 删除消息 + 提示;
 * emoji 渐进模式下用户入群时未被禁言,此时升级为永久禁言;其他模式用户本就被禁言(理论上收不到)。
 */
@Slf4j
@Component
public class PendingVerificationGuard {

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private CaptchaManagerCacheMap captchaManagerCacheMap;

    @Autowired
    private RestrictOrUnrestrictUser restrictOrUnrestrictUser;

    @Autowired
    private TimerDelete timerDelete;

    /**
     * 返回 true 表示该消息来自未验证用户并已被处理(删除),调用方应跳过后续链路。
     */
    public boolean check(AbsSender sender, Update update) throws TelegramApiException {
        if (update.getMessage() == null
                || !(update.getMessage().getChat().isGroupChat() || update.getMessage().getChat().isSuperGroupChat())) {
            return false;
        }
        String groupId = update.getMessage().getChatId().toString();
        String userId = update.getMessage().getFrom().getId().toString();
        Integer messageId = update.getMessage().getMessageId();
        String firstName = update.getMessage().getFrom().getFirstName();

        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(groupId);
        if (groupInfoWithBLOBs == null || !"open".equals(groupInfoWithBLOBs.getIntogroupcheckflag())
                || HighDefenseVerification.enabled(groupInfoWithBLOBs)) {
            return false;
        }
        synchronized (captchaManagerCacheMap.lock(userId, groupId)) {
            // 存在未完成的验证会话即视为未验证(验证通过/超时会清理会话)
            Integer attempt = captchaManagerCacheMap.getAttemptForUser(userId, groupId);
            if (attempt == null) {
                return false;
            }
            try {
                sender.execute(new DeleteMessage(groupId, messageId));
            } catch (TelegramApiException e) {
                log.debug("删除未验证用户消息失败: groupId={}, messageId={}", groupId, messageId);
            }
            if ("emoji".equals(groupInfoWithBLOBs.getCaptchamode())) {
                // 渐进式模式:此刻才升级为永久禁言
                restrictOrUnrestrictUser.restrictUser(sender, Long.valueOf(userId), groupId, 0L);
            }
            String text = String.format("⛔ 用户 <b><a href=\"tg://user?id=%s\">%s</a></b> 尚未完成入群验证，消息已被删除。请点击群内验证按钮或私聊 Bot 完成验证！", userId, firstName);
            SendMessage notice = new SendMessage();
            notice.setChatId(groupId);
            notice.setText(text);
            notice.setParseMode(ParseMode.HTML);
            timerDelete.sendTimedMessage(sender, notice, 15);
            return true;
        }
    }
}
