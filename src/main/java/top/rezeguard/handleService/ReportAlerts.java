package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatAdministrators;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
public class ReportAlerts {
    private final GovernanceFeed feed;

    public ReportAlerts(GovernanceFeed feed) {
        this.feed = feed;
    }

    void send(AbsSender sender, long group, long report, Message target) {
        try {
            Long channel = feed.channel(group);
            if (channel != null && publish(sender, channel, group, report, target)) return;
            for (var admin : sender.execute(GetChatAdministrators.builder().chatId(Long.toString(group)).build())) {
                if (admin instanceof ChatMemberOwner) {
                    publish(sender, admin.getUser().getId(), group, report, target);
                    break;
                }
            }
        } catch (TelegramApiException e) {
            log.warn("举报通知未确认，举报仍可在群管待办处理：group={}, report={}", group, report, e);
        }
    }

    private boolean publish(AbsSender sender, long chat, long group, long report, Message target) {
        String prefix = "gov:r:" + group + ":" + report + ":";
        List<InlineKeyboardButton> actions = new ArrayList<>(List.of(
                GovernanceCallbacks.callback("删消息", prefix + "d"), GovernanceCallbacks.callback("禁言 1h", prefix + "m"),
                GovernanceCallbacks.callback("封禁", prefix + "b"), GovernanceCallbacks.callback("忽略", prefix + "i")));
        String name = target.getChat().getUserName();
        if (name != null && name.matches("[A-Za-z0-9_]+")) {
            actions.add(InlineKeyboardButton.builder().text("查看原消息").url("https://t.me/" + name + "/" + target.getMessageId()).build());
        } else if (Long.toString(group).startsWith("-100")) {
            actions.add(InlineKeyboardButton.builder().text("查看原消息")
                    .url("https://t.me/c/" + Long.toString(group).substring(4) + "/" + target.getMessageId()).build());
        }
        try {
            return sender.execute(SendMessage.builder().chatId(Long.toString(chat))
                    .text("待处理举报 #" + report + " · 群 " + group + "\n原消息 ID " + target.getMessageId())
                    .replyMarkup(GovernanceCallbacks.buttons(actions)).build()) != null;
        } catch (TelegramApiException e) {
            log.warn("无法递送举报通知：group={}, report={}, chat={}", group, report, chat, e);
            return false;
        }
    }
}
