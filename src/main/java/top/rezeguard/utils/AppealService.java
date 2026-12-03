package top.rezeguard.utils;

import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.handleService.PunishmentReview;

import java.util.List;

@Component
public class AppealService {
    private final PunishmentReview reviews;

    public AppealService(PunishmentReview reviews) {
        this.reviews = reviews;
    }

    public boolean command(AbsSender sender, Message message) throws TelegramApiException {
        String[] parts = message.getText().strip().split("\\s+", 4);
        boolean mine = "/mycases".equalsIgnoreCase(parts[0]);
        if (!mine && !"/appeal".equalsIgnoreCase(parts[0])) return false;
        if (!message.getChat().isUserChat() || !message.getChatId().equals(message.getFrom().getId())) return false;

        long user = message.getFrom().getId();
        String text;
        if (parts.length < 2 || !parts[1].matches("-[1-9][0-9]{0,17}")) {
            text = "请输入群组 ID，例如 /mycases -1001234567890。";
        } else if (mine) {
            List<PunishmentReview.Case> cases = reviews.mine(parts[1], user);
            if (cases.isEmpty()) {
                text = "该群没有你的近期处罚记录。";
            } else {
                StringBuilder summary = new StringBuilder("我的近期处置 · ").append(parts[1]);
                for (PunishmentReview.Case entry : cases) {
                    summary.append("\n#").append(entry.id).append(" · ").append(PunishmentReview.label(entry.action))
                            .append(" · ").append(entry.status()).append(" · ").append(entry.created);
                }
                summary.append("\n\n申诉方式：/appeal ").append(parts[1]).append(" 案件编号 理由");
                text = summary.toString();
            }
        } else if (parts.length < 4 || !parts[2].matches("#?[1-9][0-9]{0,18}")) {
            text = "请发送 /appeal 群组ID 案件编号 理由。";
        } else if (parts[3].codePointCount(0, parts[3].length()) > 300) {
            text = "申诉理由最多 300 字。";
        } else {
            Long id = parseId(parts[2]);
            text = id != null && reviews.appeal(parts[1], id, user, parts[3])
                    ? "申诉已提交。用 /mycases 查看复核结果。"
                    : "此案件无法提交申诉。请用 /mycases 查看可申诉记录。";
        }
        sender.execute(SendMessage.builder().chatId(Long.toString(user)).text(text).build());
        return true;
    }

    public boolean handleLegacy(AbsSender sender, CallbackQuery query, AnswerCallbackQuery answer)
            throws TelegramApiException {
        String[] parts = query.getData().split("_", -1);
        boolean request = "appealReq".equals(parts[0]);
        if (!request && !"adminAppealYes".equals(parts[0]) && !"adminAppealNo".equals(parts[0])) return false;
        if (parts.length != 3 || query.getMessage() == null
                || !parts[1].equals(query.getMessage().getChatId().toString())
                || (request && !parts[2].equals(query.getFrom().getId().toString()))) {
            answer.setText("此申诉入口无效。");
        } else if (request) {
            answer.setText("请在 Reze 私聊发送 /mycases " + parts[1] + "，选择具体处罚后重新提交。");
        } else {
            answer.setText("旧审批按钮已停用。请在群管工作台打开「处罚复核」。");
        }
        sender.execute(answer);
        return true;
    }

    private Long parseId(String raw) {
        try {
            return Long.valueOf(raw.startsWith("#") ? raw.substring(1) : raw);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
