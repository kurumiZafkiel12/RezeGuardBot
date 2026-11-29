package top.rezeguard.handleService;

import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.utils.ManagementMenu;
import top.rezeguard.utils.SendContent;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Interactive private-chat preview for every verification mode (zero impact on real group permissions).
 */
@Service
public class VerificationPreviewService {
    private static final String[][] EMOJI_POOL = {
            {"🍎", "苹果"}, {"🍌", "香蕉"}, {"🍉", "西瓜"}, {"🍇", "葡萄"},
            {"🍓", "草莓"}, {"🍒", "樱桃"}, {"🚗", "汽车"}, {"✈️", "飞机"},
            {"🐱", "小猫"}, {"🐶", "小狗"}, {"🐼", "熊猫"}, {"🦊", "狐狸"}
    };

    private final SecureRandom random = new SecureRandom();
    private final Map<Long, Integer> expectedIndex = new ConcurrentHashMap<>();
    private final SendContent sendContent;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private top.rezeguard.utils.CheckUser checkUser;

    public VerificationPreviewService(SendContent sendContent) {
        this.sendContent = sendContent;
    }

    public void showPreviewMenu(AbsSender sender, Update update, String groupName, String groupId) throws TelegramApiException {
        KeywordsFormat page = new KeywordsFormat();
        page.setReplyText(ManagementMenu.header("验证方式预览", groupName, groupId)
                + "选择任意一种验证方式即可在当前私聊直接体验真实交互效果，不会影响任何群权限。");
        page.setKeywordsButtons(List.of(
                "🧪 预览 · 渐进表情验证##previewVerifyMode:emoji%%🧮 预览 · 算术验证##previewVerifyMode:compute",
                "📢 预览 · 关注关联频道##previewVerifyMode:joinChannel%%🛡️ 试用 · 高防私聊键盘$$https://t.me/"
                        + botName() + "?start=_previewVerify" + groupId,
                "返回入群验证设置##changeGroupCheckStatus"));
        sender.execute(sendContent.editResponseMessage(update, page, "html"));
    }

    public void showModePreview(AbsSender sender, Update update, String mode, String groupName, String groupId) throws TelegramApiException {
        long userId = update.getCallbackQuery().getFrom().getId();
        switch (mode) {
            case "emoji":
                renderEmojiPreview(sender, update, userId, groupName, groupId);
                break;
            case "compute":
                renderComputePreview(sender, update, userId, groupName, groupId);
                break;
            case "joinChannel":
                renderJoinChannelPreview(sender, update, groupName, groupId);
                break;
            default:
                showPreviewMenu(sender, update, groupName, groupId);
        }
    }

    public void handlePreviewAnswer(AbsSender sender, Update update, AnswerCallbackQuery answer, String callbackData)
            throws TelegramApiException {
        long userId = update.getCallbackQuery().getFrom().getId();
        if ("previewVerifyAns:channel".equals(callbackData)) {
            answer.setText("✅ 预览通过！真实场景下这里会校验成员是否已关注关联频道，通过后自动解除限制。");
            answer.setShowAlert(true);
            sender.execute(answer);
            return;
        }
        String suffix = callbackData.substring("previewVerifyAns:".length());
        int chosen;
        try {
            chosen = Integer.parseInt(suffix);
        } catch (NumberFormatException e) {
            answer.setText("预览已过期，请重新打开预览。");
            sender.execute(answer);
            return;
        }
        Integer expected = expectedIndex.get(userId);
        if (expected == null) {
            answer.setText("预览会话已过期，请点击下方重新生成。");
            sender.execute(answer);
            return;
        }
        if (expected == chosen) {
            expectedIndex.remove(userId);
            answer.setText("✅ 验证通过！（预览模式：不会改动任何群成员状态）");
            answer.setShowAlert(true);
            sender.execute(answer);
            EditMessageText done = EditMessageText.builder()
                    .chatId(update.getCallbackQuery().getMessage().getChatId().toString())
                    .messageId(update.getCallbackQuery().getMessage().getMessageId())
                    .text("✅ <b>预览验证通过！</b>\n真实入群场景下，成员此时即可正常在群内发言。")
                    .parseMode("HTML")
                    .replyMarkup(sendContent.editResponseMessage(update, backButtons(), "html").getReplyMarkup())
                    .build();
            sender.execute(done);
        } else {
            answer.setText("❌ 选择错误，请重试（预览模式）。");
            sender.execute(answer);
        }
    }

    private void renderEmojiPreview(AbsSender sender, Update update, long userId, String groupName, String groupId)
            throws TelegramApiException {
        List<String[]> pool = new ArrayList<>();
        Collections.addAll(pool, EMOJI_POOL);
        Collections.shuffle(pool, random);
        List<String[]> choices = pool.subList(0, 6);
        int targetIdx = random.nextInt(6);
        expectedIndex.put(userId, targetIdx);

        String targetLabel = choices.get(targetIdx)[1];
        KeywordsFormat page = new KeywordsFormat();
        page.setReplyText(ManagementMenu.header("预览 · 渐进表情验证", groupName, groupId)
                + "请在 90 秒内点击与 <b>「" + targetLabel + "」</b> 对应的表情完成验证：\n（此为预览，点击测试不会影响群权限）");
        String row1 = choices.get(0)[0] + "##previewVerifyAns:0%%" + choices.get(1)[0] + "##previewVerifyAns:1%%" + choices.get(2)[0] + "##previewVerifyAns:2";
        String row2 = choices.get(3)[0] + "##previewVerifyAns:3%%" + choices.get(4)[0] + "##previewVerifyAns:4%%" + choices.get(5)[0] + "##previewVerifyAns:5";
        page.setKeywordsButtons(List.of(row1, row2, "🔄 换一题##previewVerifyMode:emoji%%返回预览列表##previewVerifyMenu"));
        sender.execute(sendContent.editResponseMessage(update, page, "html"));
    }

    private void renderComputePreview(AbsSender sender, Update update, long userId, String groupName, String groupId)
            throws TelegramApiException {
        int a = 1 + random.nextInt(15);
        int b = 1 + random.nextInt(15);
        int correct = a + b;
        List<Integer> options = new ArrayList<>();
        options.add(correct);
        while (options.size() < 4) {
            int candidate = Math.max(2, correct + random.nextInt(11) - 5);
            if (!options.contains(candidate)) {
                options.add(candidate);
            }
        }
        Collections.shuffle(options, random);
        int targetIdx = options.indexOf(correct);
        expectedIndex.put(userId, targetIdx);

        KeywordsFormat page = new KeywordsFormat();
        page.setReplyText(ManagementMenu.header("预览 · 算术验证", groupName, groupId)
                + "请计算 <b>" + a + " + " + b + " = ?</b> 并点击正确答案：\n（此为预览，点击测试不会影响群权限）");
        String row = options.get(0) + "##previewVerifyAns:0%%" + options.get(1) + "##previewVerifyAns:1%%"
                + options.get(2) + "##previewVerifyAns:2%%" + options.get(3) + "##previewVerifyAns:3";
        page.setKeywordsButtons(List.of(row, "🔄 换一题##previewVerifyMode:compute%%返回预览列表##previewVerifyMenu"));
        sender.execute(sendContent.editResponseMessage(update, page, "html"));
    }

    private void renderJoinChannelPreview(AbsSender sender, Update update, String groupName, String groupId)
            throws TelegramApiException {
        String channelUrl = null;
        String channelTitle = null;
        if (checkUser != null && groupId != null) {
            try {
                Map<String, String> linked = checkUser.getLinkedChatInfo(sender, groupId);
                if (linked != null) {
                    channelUrl = linked.get("LinkedChatString");
                    channelTitle = linked.get("LinkedChatTitle");
                }
            } catch (TelegramApiException ignored) {
                // Group has no accessible linked channel yet.
            }
        }
        KeywordsFormat page = new KeywordsFormat();
        List<String> buttons = new ArrayList<>();
        if (channelUrl != null && channelUrl.startsWith("https://")) {
            String label = channelTitle == null ? "本群关联频道" : "「" + ManagementMenu.escape(channelTitle) + "」";
            page.setReplyText(ManagementMenu.header("预览 · 关注关联频道", groupName, groupId)
                    + "新成员入群后会看到如下引导：\n「请先点击下方按钮订阅" + label + "，再点击【完成验证】解除禁言。」\n（此为预览，点击测试不会影响群权限）");
            buttons.add("👉订阅频道$$" + channelUrl + "%%🔄 模拟点击完成验证##previewVerifyAns:channel");
        } else {
            page.setReplyText(ManagementMenu.header("预览 · 关注关联频道", groupName, groupId)
                    + "新成员入群后会看到「👉订阅频道」一键跳转按钮和「🔄完成验证」按钮。\n⚠️ 当前群尚未关联公开频道（或机器人暂无权获取频道链接）；在群设置中关联频道并把 Bot 设为频道管理员后，此处会自动生成真实跳转按钮。");
            buttons.add("🔄 模拟点击完成验证##previewVerifyAns:channel");
        }
        buttons.add("返回预览列表##previewVerifyMenu");
        page.setKeywordsButtons(buttons);
        sender.execute(sendContent.editResponseMessage(update, page, "html"));
    }

    private KeywordsFormat backButtons() {
        KeywordsFormat k = new KeywordsFormat();
        k.setReplyText("ok");
        k.setKeywordsButtons(List.of("返回预览列表##previewVerifyMenu%%返回入群验证设置##changeGroupCheckStatus"));
        return k;
    }

    String botName() {
        return BaseInfo.getBotName();
    }
}
