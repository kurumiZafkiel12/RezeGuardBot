package top.rezeguard.utils.aiMessageCheck;

import cn.hutool.core.util.StrUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.handleService.AiRateLimiter;
import top.rezeguard.handleService.MultimodalAiService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.CheckUser;

import java.io.File;

/**
 * 媒体审核链:多模态视觉模型直接读图判定(替代 Google Vision SafeSearch+OCR)。
 * 覆盖 photo/document/sticker/video/videoNote/animation(GIF),失败按 fail-open 处理不处罚。
 */
@Slf4j
@Component
public class AiCheckMedia {

    @Autowired
    private GroupInfoService groupInfoService;

    @Autowired
    private BotRecordService botRecordService;

    @Autowired
    private MultimodalAiService multimodalAiService;

    @Autowired
    private AiCheckMessage aiCheckMessage;

    @Autowired
    private CheckUser checkUser;

    @Autowired
    private AiRateLimiter aiRateLimiter;

    public void checkMedia(AbsSender sender, Update update) throws TelegramApiException {
        String groupId = update.getMessage().getChatId().toString();
        String userId = update.getMessage().getFrom().getId().toString();
        Integer messageId = update.getMessage().getMessageId();
        String firstName = update.getMessage().getFrom().getFirstName();
        String userName = StrUtil.concat(true, firstName, update.getMessage().getFrom().getLastName());
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(groupId);
        if (groupInfoWithBLOBs != null && "open".equals(groupInfoWithBLOBs.getAiflag())) {
            // 管理员豁免AI审核
            if (checkUser.isGroupAdmin(sender, update)) {
                return;
            }
            BotRecord botRecord = botRecordService.selBotRecordByGidAndUid(groupId, userId);
            if (botRecord != null) {
                if (aiCheckMessage.violationGate(sender, groupId, userId, firstName, messageId, botRecord, "media")) {
                    return;
                }
                if (botRecord.getNormalcount() != null && botRecord.getNormalcount() >= 5) {
                    return;
                }
                String fileId = extractMediaFileId(update);
                if (StringUtils.hasText(fileId)) {
                    GetFile getFile = GetFile.builder()
                            .fileId(fileId)
                            .build();
                    String url = sender.execute(getFile).getFileUrl(BaseInfo.getBotToken());
                    File file = multimodalAiService.downloadFileWithOkHttp(url);
                    if (file != null) {
                        try {
                            if (!aiRateLimiter.tryAcquire(userId, groupId)) {
                                log.warn("AI审核限流,跳过本次媒体检测: groupId={}, userId={}", groupId, userId);
                                return;
                            }
                            try {
                                String caption = update.getMessage().getCaption();
                                MultimodalAiService.AiVerdict verdict = multimodalAiService.analyzeImage(file, caption, userName);
                                if (!verdict.isValid()) {
                                    log.warn("多模态媒体审核无有效结果,跳过处罚: groupId={}, userId={}", groupId, userId);
                                    return;
                                }
                                String content = StringUtils.hasText(caption) ? userName + "," + caption : userName;
                                aiCheckMessage.handleAiVerdict(sender, groupId, userId, firstName, messageId, botRecord,
                                        content, verdict.getSpamChance(), verdict.getSpamReason(), verdict.getRawReply(), "media");
                            } finally {
                                aiRateLimiter.release();
                            }
                        } finally {
                            if (!file.delete()) {
                                log.warn("媒体审核临时文件清理失败: {}", file.getAbsolutePath());
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 从消息中提取媒体文件ID:photo 取最大尺寸,其余取缩略图;补齐原版遗漏的 animation(GIF)。
     */
    private String extractMediaFileId(Update update) {
        if (update.getMessage().hasPhoto()) {
            return update.getMessage().getPhoto().get(update.getMessage().getPhoto().size() - 1).getFileId();
        }
        if (update.getMessage().hasAnimation() && update.getMessage().getAnimation().getThumbnail() != null) {
            return update.getMessage().getAnimation().getThumbnail().getFileId();
        }
        if (update.getMessage().hasDocument() && update.getMessage().getDocument().getThumbnail() != null) {
            return update.getMessage().getDocument().getThumbnail().getFileId();
        }
        if (update.getMessage().hasSticker() && update.getMessage().getSticker().getThumbnail() != null) {
            return update.getMessage().getSticker().getThumbnail().getFileId();
        }
        if (update.getMessage().hasVideo() && update.getMessage().getVideo().getThumbnail() != null) {
            return update.getMessage().getVideo().getThumbnail().getFileId();
        }
        if (update.getMessage().hasVideoNote() && update.getMessage().getVideoNote().getThumbnail() != null) {
            return update.getMessage().getVideoNote().getThumbnail().getFileId();
        }
        return "";
    }
}
