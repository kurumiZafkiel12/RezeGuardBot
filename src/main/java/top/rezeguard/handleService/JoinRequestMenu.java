package top.rezeguard.handleService;

import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

@Service
public class JoinRequestMenu {
    public static final String PREFIX = "joinq:";
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private final JoinRequestInbox inbox;

    public JoinRequestMenu(JoinRequestInbox inbox) {
        this.inbox = inbox;
    }

    void open(AbsSender sender, long actor, long group) throws TelegramApiException {
        String issue = inbox.permissionIssue(sender, group, actor);
        if (issue != null) {
            sender.execute(SendMessage.builder().chatId(Long.toString(actor)).text(issue).build());
            return;
        }
        Page view = list(group, false, 0);
        sender.execute(SendMessage.builder().chatId(Long.toString(actor)).text(view.text)
                .replyMarkup(new InlineKeyboardMarkup(view.buttons)).disableWebPagePreview(true).build());
    }

    public void handle(AbsSender sender, CallbackQuery callback) throws TelegramApiException {
        AnswerCallbackQuery answer = new AnswerCallbackQuery();
        answer.setCallbackQueryId(callback.getId());
        if (!(callback.getMessage() instanceof Message) || callback.getFrom() == null
                || !callback.getFrom().getId().equals(callback.getMessage().getChatId())) {
            answer.setText("请在 Reze 私聊中打开入群审批。");
            sender.execute(answer);
            return;
        }
        String[] parts = callback.getData().split(":", -1);
        long group;
        long id;
        try {
            if (parts.length < 3 || parts.length > 4) throw new NumberFormatException();
            group = Long.parseLong(parts[1]);
            id = parts.length == 4 ? Long.parseLong(parts[3]) : 0;
            if (group >= 0 || (parts.length == 4 && id <= 0)) throw new NumberFormatException();
        } catch (NumberFormatException invalid) {
            answer.setText("审批入口无效，请重新打开队列。");
            sender.execute(answer);
            return;
        }
        long actor = callback.getFrom().getId();
        String issue = inbox.permissionIssue(sender, group, actor);
        if (issue != null) {
            answer.setText(issue);
            sender.execute(answer);
            return;
        }

        Page view;
        switch (parts[2]) {
            case "pending":
            case "closed":
                view = list(group, "closed".equals(parts[2]), id);
                break;
            case "open":
            case "askApprove":
            case "askDecline":
                view = details(group, id, parts[2], "");
                break;
            case "approve":
            case "decline":
                String result = inbox.decide(sender, group, id, actor, "approve".equals(parts[2]));
                view = details(group, id, "open", result);
                break;
            default:
                answer.setText("审批入口无效，请重新打开队列。");
                sender.execute(answer);
                return;
        }
        sender.execute(answer);
        try {
            sender.execute(EditMessageText.builder().chatId(Long.toString(actor))
                    .messageId(callback.getMessage().getMessageId()).text(view.text)
                    .replyMarkup(new InlineKeyboardMarkup(view.buttons)).disableWebPagePreview(true).build());
        } catch (TelegramApiRequestException e) {
            if (!Integer.valueOf(400).equals(e.getErrorCode()) || e.getApiResponse() == null
                    || !e.getApiResponse().contains("message is not modified")) throw e;
        }
    }

    private Page list(long group, boolean closed, long cursor) {
        List<JoinRequestInbox.Request> rows = inbox.list(group, closed, cursor == 0 ? Long.MAX_VALUE : cursor);
        Page page = new Page(header(group) + (closed ? "\n已处理申请" : "\n待处理申请")
                + (rows.isEmpty() ? "\n暂无记录。"
                : "\n选择申请查看详细信息。"));
        int shown = Math.min(JoinRequestInbox.PAGE_SIZE, rows.size());
        for (int i = 0; i < shown; i++) {
            JoinRequestInbox.Request row = rows.get(i);
            String name = row.name.isEmpty() ? Long.toString(row.user) : row.name;
            String label = name.codePoints().limit(24).collect(StringBuilder::new,
                    StringBuilder::appendCodePoint, StringBuilder::append).toString();
            page.buttons.add(List.of(button(group, "open", row.id, label + " · " + JoinRequestInbox.label(row.state))));
        }
        if (rows.size() > shown) {
            page.buttons.add(List.of(button(group, closed ? "closed" : "pending", rows.get(shown - 1).id, "下一页")));
        }
        page.buttons.add(List.of(button(group, "pending", 0, "待处理 / 刷新"), button(group, "closed", 0, "已处理")));
        return page;
    }

    private Page details(long group, long id, String action, String feedback) {
        JoinRequestInbox.Request row = inbox.find(group, id);
        if (row == null) {
            return new Page(header(group) + "\n" + (feedback.isEmpty() ? "这条申请已更新或不存在。" : feedback),
                    List.of(List.of(button(group, "pending", 0, "返回队列"))));
        }
        boolean canApprove = "pending".equals(row.state) || "approving".equals(row.state);
        boolean canDecline = "pending".equals(row.state) || "declining".equals(row.state);
        boolean available = row.leaseUntil <= JoinRequestInbox.now();
        boolean askApprove = "askApprove".equals(action) && canApprove && available;
        boolean askDecline = "askDecline".equals(action) && canDecline && available;
        Page page = new Page(header(group) + "\n申请人：" + row.name + "（" + row.user + "）"
                + "\n时间：" + DISPLAY_TIME.format(Instant.ofEpochSecond(row.requestedAt))
                + "\n邀请来源：" + row.source + "\n状态：" + JoinRequestInbox.label(row.state)
                + (row.actor == null ? "" : "\n最后操作者：" + row.actor)
                + (available || !JoinRequestInbox.awaiting(row.state) ? "" : "\n操作已提交，可稍后刷新。")
                + (feedback.isEmpty() ? "" : "\n\n" + feedback)
                + (askApprove ? "\n\n确认批准这位申请人？" : askDecline ? "\n\n确认拒绝这位申请人？" : ""));
        if (askApprove || askDecline) {
            page.buttons.add(List.of(button(group, askApprove ? "approve" : "decline", id,
                    askApprove ? "确认批准" : "确认拒绝"), button(group, "open", id, "取消")));
        } else if (available && (canApprove || canDecline)) {
            List<InlineKeyboardButton> actions = new ArrayList<>();
            if (canApprove) actions.add(button(group, "askApprove", id, "approving".equals(row.state) ? "重试批准" : "批准"));
            if (canDecline) actions.add(button(group, "askDecline", id, "declining".equals(row.state) ? "重试拒绝" : "拒绝"));
            page.buttons.add(actions);
        }
        page.buttons.add(List.of(button(group, "pending", 0, "返回队列"), button(group, "open", id, "刷新本条")));
        return page;
    }

    private static String header(long group) {
        return "入群审批 · " + group;
    }

    private static InlineKeyboardButton button(long group, String action, long id, String label) {
        return InlineKeyboardButton.builder().text(label)
                .callbackData(PREFIX + group + ":" + action + (id == 0 ? "" : ":" + id)).build();
    }

    private static final class Page {
        final String text;
        final List<List<InlineKeyboardButton>> buttons;

        Page(String text) {
            this(text, new ArrayList<>());
        }

        Page(String text, List<List<InlineKeyboardButton>> buttons) {
            this.text = text;
            this.buttons = buttons;
        }
    }
}
