package top.rezeguard.handleService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.LeaveChat;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.ChatMemberUpdated;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.GroupInfoService;

@Service
public class BotFirstIntoGroup {
    @Autowired
    private GroupInfoService groupInfoService;

    public void handleMessage(AbsSender sender, Update update) throws TelegramApiException {
        Message message = update.getMessage();
        if (message.getNewChatMembers() == null) return;
        for (User user : message.getNewChatMembers()) {
            if (Boolean.TRUE.equals(user.getIsBot()) && BaseInfo.getBotName().equalsIgnoreCase(user.getUserName())) {
                register(sender, message.getChat());
                return;
            }
        }
    }

    public void handleMembership(AbsSender sender, ChatMemberUpdated update) throws TelegramApiException {
        Chat chat = update.getChat();
        if (!chat.isGroupChat() && !chat.isSuperGroupChat()) return;
        String status = update.getNewChatMember().getStatus();
        if ("member".equals(status) || "administrator".equals(status)) register(sender, chat);
    }

    private void register(AbsSender sender, Chat chat) throws TelegramApiException {
        String chatId = chat.getId().toString();
        String limit = BaseInfo.getBotLimitStatus();
        if (!"close".equals(limit) && !("open".equals(limit) && BaseInfo.getGroupWhiteList().contains(chatId))) {
            sender.execute(LeaveChat.builder().chatId(chatId).build());
            return;
        }
        if (!groupInfoService.selGroup(chatId)) return;

        GroupInfoWithBLOBs group = new GroupInfoWithBLOBs();
        group.setGroupid(chatId);
        group.setGroupname(chat.getTitle());
        group.setSettingtimestamp(String.valueOf(System.currentTimeMillis()));
        try {
            groupInfoService.addGroup(group, chat.isSuperGroupChat());
        } catch (DuplicateKeyException ignored) {
            // Telegram may send both the membership update and a service message for the same join.
        }
    }
}
