package top.rezeguard.handleService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.BanChatSenderChat;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.SendContent;
import top.rezeguard.utils.TimerDelete;

@Service
public class SpamChannelBotService {

    @Autowired
    private TimerDelete timerDelete;

    @Autowired
    private SendContent sendContent;

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired private ModerationDryRun dryRun;

    public boolean checkChannelOption(AbsSender sender, Update update) throws TelegramApiException {
        Chat senderChat = update.getMessage().getSenderChat();
        String chatId = update.getMessage().getChatId().toString();
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(chatId);
        if (groupInfoWithBLOBs != null && "open".equals(groupInfoWithBLOBs.getChannelspamflag()) && senderChat != null && "channel".equals(senderChat.getType())) {
            Chat checkChat = getLinkedChat(sender, chatId);
            if (checkChat.getLinkedChatId() != null && !senderChat.getId().equals(checkChat.getLinkedChatId())) {
                if (dryRun != null && dryRun.preview(update.getMessage(), "非绑定频道身份", "封禁频道并删除消息")) return true;
                BanChatSenderChat banChatSenderChat = BanChatSenderChat.builder().chatId(chatId).senderChatId(senderChat.getId()).build();
                sender.execute(banChatSenderChat);
                timerDelete.deleteByMessageIdImmediately(sender, chatId, update.getMessage().getMessageId());
                timerDelete.sendTimedMessage(sender, sendContent.messageText(update, "已检测到非本频道的野马甲，直接封禁！"), 20);
            }
            return true;
        }
        return false;
    }

    public Chat getLinkedChat(AbsSender sender, String chatId) throws TelegramApiException {
        GetChat getChat = GetChat.builder().chatId(chatId).build();
        return sender.execute(getChat);
    }
}
