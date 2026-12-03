package top.rezeguard.utils;

import com.mchange.lang.IntegerUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.BotApiMethod;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.send.SendVideo;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageReplyMarkup;
import org.telegram.telegrambots.meta.api.methods.groupadministration.RestrictChatMember;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.MaybeInaccessibleMessage;
import org.telegram.telegrambots.meta.api.objects.ChatPermissions;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.utils.groupCaptch.CaptchaManager;
import top.rezeguard.utils.groupCaptch.CaptchaManagerCacheMap;

import java.io.Serializable;
import java.time.Instant;
import java.util.Date;
import java.util.function.BooleanSupplier;

@Component
public class TimerDelete {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(TimerDelete.class);

    private void logVerificationExhausted(String chatId, Long userId, Integer messageId) {
        LOG.warn("Verification restriction retries exhausted: chatId={}, userId={}, messageId={}, retries=3; session retained",
                chatId, userId, messageId);
    }

    @Autowired
    private TaskScheduler taskScheduler;

    @Autowired
    private CheckUser checkUser;

    @Autowired
    private SendContent sendContent;

    @Autowired
    private CaptchaManager captchaManager;

    @Autowired
    private CaptchaManagerCacheMap captchaManagerCacheMap;

    public boolean closePrivateMenu(AbsSender sender, Update update) {
        CallbackQuery callback = update.getCallbackQuery();
        MaybeInaccessibleMessage message = callback.getMessage();
        if (message == null || !callback.getFrom().getId().equals(message.getChatId())) {
            return false;
        }
        String chatId = message.getChatId().toString();
        try {
            if (Boolean.TRUE.equals(sender.execute(new DeleteMessage(chatId, message.getMessageId())))) {
                return true;
            }
        } catch (TelegramApiException ignored) {
            // Telegram can reject deletion of older messages. Remove the buttons instead.
        }
        try {
            EditMessageReplyMarkup edit = new EditMessageReplyMarkup();
            edit.setChatId(chatId);
            edit.setMessageId(message.getMessageId());
            sender.execute(edit);
            return true;
        } catch (TelegramApiException ignored) {
            return false;
        }
    }

    public void deleteMessageImmediately(AbsSender sender, Update update) throws TelegramApiException {
        if (!checkUser.isGroupAdmin(sender, update)) {
            try {
                sender.execute(new DeleteMessage(update.getMessage().getChatId().toString(), update.getMessage().getMessageId()));
            } catch (TelegramApiException e) {
                // 这里可以捕获异常，但是我们可以选择不执行任何操作，因为我们不关心消息是否确实已经被删除
            }
        }
    }

    public void deleteMessageAfterDelay(AbsSender sender, Update update, int delayInSeconds) throws TelegramApiException {
        deleteMessageAfterDelay(sender, update, delayInSeconds, () -> false);
    }

    public void deleteMessageAfterDelay(AbsSender sender, Update update, int delayInSeconds,
                                        BooleanSupplier skipDeletion) throws TelegramApiException {
        if (!checkUser.isGroupAdmin(sender, update)) {
            Runnable task = () -> {
                if (skipDeletion.getAsBoolean()) return;
                try {
                    sender.execute(new DeleteMessage(update.getMessage().getChatId().toString(), update.getMessage().getMessageId()));
                } catch (TelegramApiException e) {
                    // 这里可以捕获异常，但是我们可以选择不执行任何操作，因为我们不关心消息是否确实已经被删除
                }
            };
            taskScheduler.schedule(task, Instant.now().plusSeconds(delayInSeconds));
        }
    }

    public <T extends Serializable, Method extends BotApiMethod<T>> String sendTimedMessage(AbsSender sender, Object sendRealType, int delayInSeconds) {
        Message response = null;
        try {
            if (sendRealType instanceof SendMessage) {
                response = sender.execute((SendMessage) sendRealType);
            } else if (sendRealType instanceof SendVideo) {
                response = sender.execute((SendVideo) sendRealType);
            } else if (sendRealType instanceof SendPhoto) {
                response = sender.execute((SendPhoto) sendRealType);
            } else {
                throw new RuntimeException("类型错误:" + sendRealType.getClass().getName());
            }
        } catch (TelegramApiException e) {
            // 这里可以捕获异常，但是我们可以选择不执行任何操作
        }
        if (response != null) {
            Integer messageId = response.getMessageId();
            Message finalResponse = response;
            Runnable task = () -> {
                try {
                    sender.execute(new DeleteMessage(finalResponse.getChatId().toString(), messageId));
                } catch (TelegramApiException e) {
                    // 这里可以捕获异常，但是我们可以选择不执行任何操作，因为我们不关心消息是否确实已经被删除
                }
            };
            taskScheduler.schedule(task, Instant.now().plusSeconds(delayInSeconds));
            return messageId.toString();
        }
        return null;
    }

    public <T extends Serializable, Method extends BotApiMethod<T>> String sendAndDeleteMessageImmediately(AbsSender sender, Method method) throws TelegramApiException {
        Serializable response = sender.execute(method);
        if (response instanceof Message) {
            Message sentMessage = (Message) response;
            sender.execute(new DeleteMessage(sentMessage.getChatId().toString(), sentMessage.getMessageId()));
            return sentMessage.getMessageId().toString();
        }
        return null;
    }

    public void deleteMessageAndNotifyAfterDelay(AbsSender sender, SendMessage sendMessage, String chatId, Integer messageId, int delayInSeconds, Long userId, int notifyDelay) {
        Runnable task = () -> {
            synchronized (captchaManagerCacheMap.lock(userId.toString(), chatId)) {
                if (messageId == null || !messageId.equals(captchaManagerCacheMap.getMessageIdForUser(userId.toString(), chatId))) return;
                captchaManager.clearMappingsForUser(userId.toString(), chatId);
                captchaManagerCacheMap.clearMappingsForUser(userId.toString(), chatId);
                deleteByMessageIdImmediately(sender, chatId, messageId);
                try {
                    // 在此发送提示消息
                    Message message = sender.execute(sendMessage);
                    deleteMessageByMessageIdDelay(sender, chatId, message.getMessageId(), notifyDelay);
                } catch (TelegramApiException e) {
                    // 如果您仍希望不论是否出现异常都发送提示，那么将发送提示的逻辑移至catch块外部
                }
            }
        };
        taskScheduler.schedule(task, Instant.now().plusSeconds(delayInSeconds));
    }

    /**
     * 渐进式验证(emoji 模式)超时链——删验证消息、清理验证状态、补执行永久禁言、发提示。
     * 禁言直接构造 RestrictChatMember,避免注入 RestrictOrUnrestrictUser 造成循环依赖。
     */
    public void deleteMessageNotifyAndRestrictAfterDelay(AbsSender sender, SendMessage sendMessage, String chatId, Integer messageId, int delayInSeconds, Long userId, int notifyDelay) {
        scheduleVerificationTimeout(sender, sendMessage, chatId, messageId, delayInSeconds, userId, notifyDelay, 0);
    }

    // Initial deadline stays unchanged; retry at most three times with 15/30/60s backoff.
    // Exhaustion keeps the session available for verification or administrator recovery.
    private void scheduleVerificationTimeout(AbsSender sender, SendMessage sendMessage, String chatId,
            Integer messageId, int delayInSeconds, Long userId, int notifyDelay, int retry) {
        Runnable task = () -> {
            synchronized (captchaManagerCacheMap.lock(userId.toString(), chatId)) {
                if (messageId == null || !messageId.equals(captchaManagerCacheMap.getMessageIdForUser(userId.toString(), chatId))) return;
                boolean restricted;
                try {
                    RestrictChatMember restrictChatMember = new RestrictChatMember();
                    restrictChatMember.setChatId(chatId);
                    restrictChatMember.setUserId(userId);
                    ChatPermissions permissions = new ChatPermissions();
                    permissions.setCanSendMessages(false);
                    permissions.setCanSendOtherMessages(false);
                    permissions.setCanSendPolls(false);
                    permissions.setCanAddWebPagePreviews(false);
                    permissions.setCanInviteUsers(false);
                    permissions.setCanPinMessages(false);
                    permissions.setCanChangeInfo(false);
                    restrictChatMember.setPermissions(permissions);
                    restrictChatMember.setUntilDate((int) Instant.now().getEpochSecond());
                    restricted = Boolean.TRUE.equals(sender.execute(restrictChatMember));
                } catch (TelegramApiException e) {
                    restricted = false;
                }
                if (!restricted) {
                    if (retry < 3) {
                        scheduleVerificationTimeout(sender, sendMessage, chatId, messageId,
                                15 << retry, userId, notifyDelay, retry + 1);
                    } else {
                        logVerificationExhausted(chatId, userId, messageId);
                    }
                    return;
                }
                try {
                    captchaManager.clearMappingsForUser(userId.toString(), chatId);
                    captchaManagerCacheMap.clearMappingsForUser(userId.toString(), chatId);
                    deleteByMessageIdImmediately(sender, chatId, messageId);
                    Message message = sender.execute(sendMessage);
                    deleteMessageByMessageIdDelay(sender, chatId, message.getMessageId(), notifyDelay);
                } catch (TelegramApiException e) {
                    // 静默,与原超时链保持一致
                }
            }
        };
        taskScheduler.schedule(task, Instant.now().plusSeconds(delayInSeconds));
    }

    public Integer deleteMessageImmediatelyAndNotifyAfterDelay(AbsSender sender, Object sendRealType, String chatId, Integer messageId, Long userId, int notifyDelay) {
        Integer msgId = 0;
        try {
            if (messageId != null) {
                sender.execute(new DeleteMessage(chatId, messageId));
            }
            // 在此发送提示消息
            Message message;
            if (sendRealType instanceof SendMessage) {
                message = sender.execute((SendMessage) sendRealType);
            } else if (sendRealType instanceof SendVideo) {
                message = sender.execute((SendVideo) sendRealType);
            } else if (sendRealType instanceof SendPhoto) {
                message = sender.execute((SendPhoto) sendRealType);
            } else {
                throw new RuntimeException("类型错误:" + sendRealType.getClass().getName());
            }
            msgId = message.getMessageId();
            deleteMessageByMessageIdDelay(sender, chatId, msgId, notifyDelay);
        } catch (TelegramApiException e) {
            // 这里可以捕获异常，但是我们可以选择不执行任何操作，因为我们不关心消息是否确实已经被删除
        }
        return msgId;
    }

    public void deleteMessageByMessageIdDelay(AbsSender sender, String chatId, Integer messageId, int delayInSeconds) {
        Runnable task = () -> {
            try {
                if (messageId != null) {
                    sender.execute(new DeleteMessage(chatId, messageId));
                }
            } catch (TelegramApiException e) {
                // 这里可以捕获异常，但是我们可以选择不执行任何操作，因为我们不关心消息是否确实已经被删除
            }
        };
        taskScheduler.schedule(task, Instant.now().plusSeconds(delayInSeconds));
    }

    public boolean deleteByMessageIdImmediately(AbsSender sender, String chatId, Integer messageId) {
        try {
            if (messageId != null) {
                sender.execute(new DeleteMessage(chatId, messageId));
            }
            return true;
        } catch (TelegramApiException e) {
            return false;
            // 这里可以捕获异常，但是我们可以选择不执行任何操作，因为我们不关心消息是否确实已经被删除
        }
    }
}

