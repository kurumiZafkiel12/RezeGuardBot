package top.rezeguard.handleService;

import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.MaybeInaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberAdministrator;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberOwner;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.TimerDelete;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
public class GovernanceCallbacks {
    private static final Set<String> REPORT_ACTIONS = Set.of("d", "i", "m", "b");
    private final GovernanceFeed feed;
    private final GovernanceContent content;
    private final ManagedSanctions sanctions;
    private final ReportInbox reports;
    private final CheckUser users;
    private final AuditLogService audit;
    private final TimerDelete timer;

    public GovernanceCallbacks(GovernanceFeed feed, GovernanceContent content, ManagedSanctions sanctions,
                               ReportInbox reports, CheckUser users, AuditLogService audit, TimerDelete timer) {
        this.feed = feed;
        this.content = content;
        this.sanctions = sanctions;
        this.reports = reports;
        this.users = users;
        this.audit = audit;
        this.timer = timer;
    }

    public boolean command(AbsSender sender, Message message) {
        if (!message.hasText() || message.getFrom() == null) return false;
        String[] parts = message.getText().strip().split("\\s+", 3);
        if (!CheckUser.matchesModerationCommand(parts[0], "governance")) return false;
        String group = message.getChatId().toString();
        long actor = message.getFrom().getId();
        String result;
        try {
            if (message.getSenderChat() != null || Boolean.TRUE.equals(message.getFrom().getIsBot())
                    || !(sender.execute(GetChatMember.builder().chatId(group).userId(actor).build()) instanceof ChatMemberOwner)) {
                result = "请由群主以个人身份执行。";
            } else if (parts.length != 3) {
                result = "/governance channel 频道ID|off\n/governance links|matrix|matrixraid|scripts on|off\n/governance domains 域名列表|off";
            } else if ("channel".equals(parts[1])) {
                result = bind(sender, message.getChatId(), actor, parts[2]);
            } else {
                result = content.configure(group, actor, parts[1], parts[2]);
            }
        } catch (TelegramApiException | IllegalArgumentException e) {
            result = "治理设置未保存，请核对参数和权限。";
        }
        timer.sendTimedMessage(sender, SendMessage.builder().chatId(group).text(result)
                .replyToMessageId(message.getMessageId()).allowSendingWithoutReply(true).build(), 30);
        return true;
    }

    private String bind(AbsSender sender, long group, long actor, String value) throws TelegramApiException {
        Long channel = "off".equals(value) ? null : Long.parseLong(value);
        if (channel != null) {
            String destination = channel.toString();
            var chat = sender.execute(GetChat.builder().chatId(destination).build());
            if (chat == null || !"channel".equals(chat.getType())) return "请输入日志频道的数字 ID。";
            var member = sender.execute(GetChatMember.builder().chatId(destination).userId(actor).build());
            var bot = sender.execute(GetChatMember.builder().chatId(destination).userId(BaseInfo.getBotId()).build());
            if (!(member instanceof ChatMemberOwner) && (!(member instanceof ChatMemberAdministrator)
                    || !Boolean.TRUE.equals(((ChatMemberAdministrator) member).getCanPostMessages()))) {
                return "请在日志频道拥有发布权限。";
            }
            if (!(bot instanceof ChatMemberAdministrator)
                    || !Boolean.TRUE.equals(((ChatMemberAdministrator) bot).getCanPostMessages())) return "请授予 Bot 频道发布权限。";
        }
        feed.setChannel(group, channel);
        audit.record(Long.toString(group), Long.toString(actor), "GOVERNANCE_SETTINGS",
                channel == null ? "停用日志频道" : "设置日志频道 " + channel, null, null);
        return channel == null ? "已停用日志频道。" : "已设置日志频道。";
    }

    public boolean handle(AbsSender sender, Update update) throws TelegramApiException {
        var query = update.getCallbackQuery();
        if (query.getData() == null || !query.getData().startsWith("gov:")) return false;
        String result;
        try {
            result = resolve(sender, query.getMessage(), query.getFrom().getId(), query.getData().split(":", -1));
        } catch (TelegramApiException | IllegalArgumentException e) {
            result = "操作未获确认，请稍后重试。";
        }
        sender.execute(AnswerCallbackQuery.builder().callbackQueryId(query.getId()).text(result).showAlert(true).build());
        return true;
    }

    private String resolve(AbsSender sender, MaybeInaccessibleMessage message, long actor, String[] parts)
            throws TelegramApiException {
        if (message == null || parts.length < 4) return "该操作不可用。";
        long group = Long.parseLong(parts[2]);
        long id = Long.parseLong(parts[3]);
        String source = parts[2];
        boolean fromChannel = Objects.equals(feed.channel(group), message.getChatId());
        if ("u".equals(parts[1]) && parts.length == 4 && fromChannel) {
            if (!users.hasLivePermission(sender, source, actor, CheckUser.Permission.RESTRICT_MEMBERS)) return "缺少源群处置权限。";
            var entry = feed.entry(group, id);
            if (entry == null || entry.user() == null || entry.sanction() == null
                    || !entry.sanction().matches("sanction:[0-9a-f]{32}:[mb]")) return "该处罚不可撤销。";
            String[] key = entry.sanction().split(":");
            return sanctions.undo(sender, source, Long.parseLong(entry.user()), "m".equals(key[2]), key[1], actor);
        }
        if (!"r".equals(parts[1]) || parts.length != 5 || !REPORT_ACTIONS.contains(parts[4])
                || (!fromChannel && !Objects.equals(message.getChatId(), actor))) {
            return "该操作不可用。";
        }
        String action = parts[4];
        var permission = "d".equals(action) || "i".equals(action)
                ? CheckUser.Permission.DELETE_MESSAGES : CheckUser.Permission.RESTRICT_MEMBERS;
        if (!users.hasLivePermission(sender, source, actor, permission)) return "缺少源群裁决权限。";
        if ("d".equals(action) || "i".equals(action)) return reports.decide(sender, group, id, actor, "d".equals(action));
        return reports.decideSanction(sender, group, id, actor, "m".equals(action), sanctions, users);
    }

    static InlineKeyboardButton callback(String label, String data) {
        return InlineKeyboardButton.builder().text(label).callbackData(data).build();
    }

    static InlineKeyboardMarkup buttons(List<InlineKeyboardButton> actions) {
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        for (int index = 0; index < actions.size(); index += 2) {
            rows.add(actions.subList(index, Math.min(index + 2, actions.size())));
        }
        return new InlineKeyboardMarkup(rows);
    }
}
