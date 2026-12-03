package top.rezeguard.utils;

import cn.hutool.core.util.StrUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Component
public class CheckUser {

    public enum Permission {
        RESTRICT_MEMBERS, DELETE_MESSAGES, INVITE_USERS
    }

    @Autowired
    private AdminList adminList;

    @CacheEvict(value = "adminsCache", allEntries = true, beforeInvocation = true)
    public String fetchHighAdminList(AbsSender sender, Update update) throws TelegramApiException {
        return adminList.getAdmins(sender, update.getMessage().getChatId().toString()).stream()
                .filter(admin ->
                        (admin instanceof ChatMemberAdministrator && ((ChatMemberAdministrator) admin).getIsAnonymous()) || admin instanceof ChatMemberOwner
                ).map(admin -> String.valueOf(admin.getUser().getId()))
                .collect(Collectors.joining("|"));
    }

    public boolean isGroupChannel(AbsSender sender, Update update) throws TelegramApiException {
        Chat senderChat = update.getMessage().getSenderChat();
        String chatId = update.getMessage().getChatId().toString();
        if (senderChat != null && "channel".equals(senderChat.getType())) {
            GetChat getChat = GetChat.builder().chatId(chatId).build();
            Chat checkChat = sender.execute(getChat);
            return checkChat.getLinkedChatId() != null && senderChat.getId().equals(checkChat.getLinkedChatId());
        }
        return false;
    }


    public boolean isGroupAdmin(AbsSender sender, Update update) throws TelegramApiException {
        for (ChatMember admin : adminList.getAdmins(sender, update.getMessage().getChatId().toString())) {
            if ("GroupAnonymousBot".equals(update.getMessage().getFrom().getUserName()) || admin.getUser().getId().equals(update.getMessage().getFrom().getId()) || isGroupChannel(sender, update)) {
                return true;
            }
        }
        return false; // 如果用户不是管理员
    }

    public boolean isLiveGroupAdministrator(AbsSender sender, String group, long user) throws TelegramApiException {
        ChatMember member = sender.execute(GetChatMember.builder().chatId(group).userId(user).build());
        return member == null || member instanceof ChatMemberOwner || member instanceof ChatMemberAdministrator;
    }

    public boolean hasLivePermission(AbsSender sender, Message message, Permission... permissions) {
        if (message.getFrom() == null || message.getSenderChat() != null
                || Boolean.TRUE.equals(message.getFrom().getIsBot())) {
            return false;
        }
        return hasLivePermission(sender, message.getChatId().toString(), message.getFrom().getId(), permissions);
    }

    public boolean hasLivePermission(AbsSender sender, String chatId, long userId, Permission... permissions) {
        try {
            ChatMember member = sender.execute(GetChatMember.builder().chatId(chatId).userId(userId).build());
            if (member instanceof ChatMemberOwner) return true;
            if (!(member instanceof ChatMemberAdministrator)) return false;
            ChatMemberAdministrator admin = (ChatMemberAdministrator) member;
            for (Permission permission : permissions) {
                Boolean allowed;
                switch (permission) {
                    case RESTRICT_MEMBERS: allowed = admin.getCanRestrictMembers(); break;
                    case DELETE_MESSAGES: allowed = admin.getCanDeleteMessages(); break;
                    case INVITE_USERS: allowed = admin.getCanInviteUsers(); break;
                    default: return false;
                }
                if (!Boolean.TRUE.equals(allowed)) return false;
            }
            return permissions.length > 0;
        } catch (TelegramApiException e) {
            return false;
        }
    }

    public static boolean matchesModerationCommand(String text, String name) {
        String token = text.split("\\s+", 2)[0];
        int at = token.indexOf('@');
        String actual = at < 0 ? token : token.substring(0, at);
        if (!("/" + name).equalsIgnoreCase(actual) && !("!" + name).equalsIgnoreCase(actual)) return false;
        return at < 0 || token.substring(at + 1).equalsIgnoreCase(BaseInfo.getBotName());
    }

    public boolean isChatOwner(AbsSender sender, Update update) throws TelegramApiException {
        String chatId;
        long uid;
        if (update.getMessage() == null) {
            chatId = update.getCallbackQuery().getMessage().getChatId().toString();
            uid = update.getCallbackQuery().getFrom().getId();
        } else {
            chatId = update.getMessage().getChatId().toString();
            uid = update.getMessage().getFrom().getId();
        }
        if (update.getMessage() != null && update.getMessage().getSenderChat() != null) return false;
        return sender.execute(GetChatMember.builder().chatId(chatId).userId(uid).build()) instanceof ChatMemberOwner;
    }

    public Map<String, String> getChatOwner(AbsSender sender, Update update) throws TelegramApiException {
        Map<String, String> map = new ConcurrentHashMap<>();
        String chatId = "";
        if (update.hasMessage()) {
            chatId = update.getMessage().getChatId().toString();
        }
        for (ChatMember admin : adminList.getAdmins(sender, chatId)) {
            if (admin instanceof ChatMemberOwner) {
                map.put("ownerId", admin.getUser().getId().toString());
                String userName = StrUtil.concat(true, admin.getUser().getFirstName(), admin.getUser().getLastName());
                map.put("ownerName", userName);
            }
        }
        return map;
    }

    @Cacheable(value = "linkedChatInfo", key = "#chatId")
    public Map<String,String> getLinkedChatInfo(AbsSender sender, String chatId) throws TelegramApiException {
        Map<String,String> map = new ConcurrentHashMap<>();
        GetChat getChat = GetChat.builder().chatId(chatId).build();
        Chat checkChat = sender.execute(getChat);
        if (checkChat == null || checkChat.getLinkedChatId() == null) {
            return map;
        }
        map.put("LinkedChatId", checkChat.getLinkedChatId().toString());
        GetChat getChat1 = GetChat.builder().chatId(checkChat.getLinkedChatId()).build();
        Chat checkChat1 = sender.execute(getChat1);
        if (checkChat1 != null) {
            if (checkChat1.getUserName() != null && !checkChat1.getUserName().isEmpty()) {
                map.put("LinkedChatString", "https://t.me/" + checkChat1.getUserName());
            } else if (checkChat1.getInviteLink() != null && !checkChat1.getInviteLink().isEmpty()) {
                map.put("LinkedChatString", checkChat1.getInviteLink());
            }
            if (checkChat1.getTitle() != null && !checkChat1.getTitle().isEmpty()) {
                map.put("LinkedChatTitle", checkChat1.getTitle());
            }
        }
        return map;
    }

}
