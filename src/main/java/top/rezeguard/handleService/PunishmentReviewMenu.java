package top.rezeguard.handleService;

import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.CopyMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import top.rezeguard.utils.CheckUser;

import java.util.ArrayList;
import java.util.List;

@Component
public class PunishmentReviewMenu {
    public static final String PREFIX = "pr:";
    private static final String NO_ACCESS = "需要该群当前的限制成员权限。";
    private final PunishmentReview reviews;
    private final ReportInbox reports;
    private final CheckUser users;

    public PunishmentReviewMenu(PunishmentReview reviews, ReportInbox reports, CheckUser users) {
        this.reviews = reviews;
        this.reports = reports;
        this.users = users;
    }

    public void open(AbsSender sender, long user, String group) throws TelegramApiException {
        Page page = allowed(sender, group, user) ? list(group, PunishmentReview.Queue.APPEALS, Long.MAX_VALUE) : new Page(NO_ACCESS, List.of());
        sender.execute(SendMessage.builder().chatId(Long.toString(user)).text(page.text).replyMarkup(page.buttons()).build());
    }

    public void handle(AbsSender sender, CallbackQuery query) throws TelegramApiException {
        AnswerCallbackQuery answer = AnswerCallbackQuery.builder().callbackQueryId(query.getId()).build();
        if (query.getMessage() == null || !query.getMessage().getChatId().equals(query.getFrom().getId())) {
            answer.setText("请在 Reze 私聊打开处罚复核。");
            sender.execute(answer);
            return;
        }
        String[] parts = query.getData().split(":", -1);
        if (parts.length < 3 || parts.length > 4 || !parts[1].matches("-[1-9][0-9]{0,17}")) {
            answer.setText("入口无效。");
            sender.execute(answer);
            return;
        }
        String group = parts[1];
        long actor = query.getFrom().getId();
        if (!allowed(sender, group, actor)) {
            answer.setText(NO_ACCESS);
            sender.execute(answer);
            return;
        }
        long id = parts.length == 4 ? caseId(parts[3]) : 0;
        String action = parts[2];
        PunishmentReview.Queue queue = queue(action);
        if (queue != null && (parts.length == 3 || id > 0)) {
            edit(sender, query, list(group, queue, id == 0 ? Long.MAX_VALUE : id));
        } else if (id > 0) {
            answer.setText(inspect(sender, query, group, actor, action, id));
        } else {
            answer.setText("入口无效。");
        }
        sender.execute(answer);
    }

    private boolean allowed(AbsSender sender, String group, long actor) {
        return users.hasLivePermission(sender, group, actor, CheckUser.Permission.RESTRICT_MEMBERS);
    }

    private String inspect(AbsSender sender, CallbackQuery query, String group, long actor,
                           String action, long id) throws TelegramApiException {
        PunishmentReview.Case entry = reviews.find(group, id);
        if (entry == null) return "该案件不存在或已过保留期。";
        switch (action) {
            case "case":
                edit(sender, query, detail(group, entry));
                return null;
            case "evidence":
                if (entry.message == null) return "该案件没有原消息编号。";
                try {
                    sender.execute(CopyMessage.builder().chatId(Long.toString(actor)).fromChatId(group)
                            .messageId(entry.message).build());
                    return "原消息已发到当前私聊。";
                } catch (TelegramApiException e) {
                    return "原消息已不可用，或 Telegram 禁止复制。";
                }
            case "keep":
            case "fix":
                if (entry.verdict != null) return "该案件已复核。";
                boolean correction = "fix".equals(action);
                String confirmation = (correction ? "记录需纠正" : "确认维持处置") + " #" + id + "？"
                        + "\n当前状态：" + entry.status()
                        + (correction ? "\n案件将进入待纠正列表。" : "\n案件将结束复核。");
                edit(sender, query, new Page(confirmation, List.of(
                        List.of(button(group, "确认", action + (entry.appealed ? "A" : "N"), id)),
                        List.of(button(group, "返回案件", "case", id)))));
                return null;
            case "keepA": case "keepN": case "fixA": case "fixN":
                boolean saved = reviews.decide(group, id, actor, action.startsWith("fix"), action.endsWith("A"));
                PunishmentReview.Case updated = reviews.find(group, id);
                if (updated != null) edit(sender, query, detail(group, updated));
                return saved ? "复核结论已保存。" : "案件状态已变化，请重新查看。";
            case "done":
            case "skip":
                if (!needsCorrection(entry)) return "该案件没有待纠正事项。";
                boolean completed = "done".equals(action);
                String prompt = completed ? "确认纠正已实际完成？" : "确认无需进一步处理？";
                edit(sender, query, new Page(prompt + "\n案件 #" + id + " · " + PunishmentReview.label(entry.action)
                        + "\n此操作只登记处理结果。", List.of(
                        List.of(button(group, "确认登记", action + "Yes", id)),
                        List.of(button(group, "返回案件", "case", id)))));
                return null;
            case "doneYes":
            case "skipYes":
                if (!needsCorrection(entry)) return "该案件没有待纠正事项。";
                boolean closed = reviews.closeCorrection(group, id, actor, "doneYes".equals(action));
                PunishmentReview.Case latest = reviews.find(group, id);
                if (latest != null) edit(sender, query, detail(group, latest));
                return closed ? "纠正结果已登记。" : "案件状态已变化，请重新查看。";
            default:
                return "入口无效。";
        }
    }

    private PunishmentReview.Queue queue(String action) {
        switch (action) {
            case "pending": return PunishmentReview.Queue.APPEALS;
            case "correct": return PunishmentReview.Queue.CORRECTIONS;
            case "recent": return PunishmentReview.Queue.RECENT;
            default: return null;
        }
    }

    private Page list(String group, PunishmentReview.Queue queue, long before) {
        List<PunishmentReview.Case> cases = reviews.list(group, queue, before);
        List<List<InlineKeyboardButton>> buttons = new ArrayList<>();
        for (int i = 0; i < Math.min(cases.size(), PunishmentReview.PAGE_SIZE); i++) {
            PunishmentReview.Case entry = cases.get(i);
            buttons.add(List.of(button(group, "#" + entry.id + " · " + PunishmentReview.label(entry.action)
                    + " · " + entry.status(), "case", entry.id)));
        }
        if (cases.size() > PunishmentReview.PAGE_SIZE) {
            String action = queue == PunishmentReview.Queue.APPEALS ? "pending"
                    : queue == PunishmentReview.Queue.CORRECTIONS ? "correct" : "recent";
            buttons.add(List.of(button(group, "下一页", action, cases.get(PunishmentReview.PAGE_SIZE - 1).id)));
        }
        buttons.add(tabs(group));
        String title = queue == PunishmentReview.Queue.APPEALS ? "待复核申诉"
                : queue == PunishmentReview.Queue.CORRECTIONS ? "待纠正" : "近期处置";
        return new Page("处罚复核 · " + group + "\n" + title
                + (cases.isEmpty() ? "\n暂无记录。" : ""), buttons);
    }

    private Page detail(String group, PunishmentReview.Case entry) {
        StringBuilder text = new StringBuilder("处罚复核 #").append(entry.id).append(" · ").append(group)
                .append("\n").append(PunishmentReview.label(entry.action)).append(" · ").append(entry.created)
                .append("\n状态：").append(entry.status());
        if (entry.user != null) text.append("\n对象：").append(entry.user);
        if (entry.reason != null) text.append("\n记录理由：").append(entry.reason);
        if (entry.note != null) text.append("\n申诉理由：").append(entry.note);
        if (entry.reviewer != null) {
            text.append("\n复核人：").append(entry.reviewer).append(" · ").append(entry.reviewedAt);
        }
        if (entry.correctionActor != null) {
            text.append("\n纠正登记人：").append(entry.correctionActor).append(" · ").append(entry.correctionTime);
        }
        List<List<InlineKeyboardButton>> buttons = new ArrayList<>();
        if (entry.message != null) {
            text.append("\n原消息编号：").append(entry.message);
            ReportInbox.Report report = reports.linkedMessage(Long.parseLong(group), entry.message);
            if (report != null) {
                text.append("\n同一消息的举报 #").append(report.id).append(" · ").append(ReportInbox.label(report.state));
                for (String reason : reports.reasons(report.id)) {
                    if (reason != null && !reason.isBlank()) text.append("\n• ").append(reason);
                }
            }
            buttons.add(List.of(button(group, "尝试查看原消息", "evidence", entry.id)));
        }
        if (entry.verdict == null) buttons.add(List.of(button(group, "维持处置", "keep", entry.id),
                button(group, "需纠正", "fix", entry.id)));
        if (needsCorrection(entry)) {
            buttons.add(List.of(button(group, "登记纠正完成", "done", entry.id),
                    button(group, "无需进一步处理", "skip", entry.id)));
        }
        buttons.add(tabs(group));
        return new Page(text.toString(), buttons);
    }

    private boolean needsCorrection(PunishmentReview.Case entry) {
        return "correction".equals(entry.verdict) && entry.correctionOutcome == null;
    }

    private List<InlineKeyboardButton> tabs(String group) {
        return List.of(button(group, "申诉待办", "pending", 0), button(group, "待纠正", "correct", 0),
                button(group, "近期处置", "recent", 0));
    }

    private InlineKeyboardButton button(String group, String text, String action, long id) {
        return InlineKeyboardButton.builder().text(text)
                .callbackData(PREFIX + group + ":" + action + (id == 0 ? "" : ":" + id)).build();
    }

    private void edit(AbsSender sender, CallbackQuery query, Page page) throws TelegramApiException {
        try {
            sender.execute(EditMessageText.builder().chatId(query.getMessage().getChatId().toString())
                    .messageId(query.getMessage().getMessageId()).text(page.text).replyMarkup(page.buttons()).build());
        } catch (TelegramApiRequestException e) {
            if (!Integer.valueOf(400).equals(e.getErrorCode()) || e.getApiResponse() == null
                    || !e.getApiResponse().contains("message is not modified")) throw e;
        }
    }

    private long caseId(String text) {
        try {
            return text.matches("[1-9][0-9]{0,18}") ? Long.parseLong(text) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static final class Page {
        final String text;
        final List<List<InlineKeyboardButton>> buttons;

        Page(String text, List<List<InlineKeyboardButton>> buttons) {
            this.text = text;
            this.buttons = buttons;
        }

        InlineKeyboardMarkup buttons() {
            return new InlineKeyboardMarkup(buttons);
        }
    }
}
