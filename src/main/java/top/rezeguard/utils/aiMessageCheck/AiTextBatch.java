package top.rezeguard.utils.aiMessageCheck;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.core.task.TaskExecutor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.sqlService.GroupInfoService;
import top.rezeguard.utils.CheckUser;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Comparator;
import java.util.stream.Collectors;

import static top.rezeguard.utils.aiMessageCheck.AuditStatus.Outcome.*;

@Slf4j
@Component
public class AiTextBatch {
    private static final int MAX_MESSAGES = 10;
    private static final int MAX_PENDING_BATCHES = 256;
    private static final long WINDOW_MS = 1200;
    private static final long MAX_WINDOW_MS = 2400;
    private static final long QUIET_MS = 350;

    private final Map<String, Batch> batches = new LinkedHashMap<>();
    private int pending;
    private final GroupInfoService groups;
    private final BotRecordService records;
    private final AiCheckMessage text;
    private final CheckUser users;
    private final TaskScheduler scheduler;
    private final AuditStatus status;
    private final TaskExecutor worker;

    public AiTextBatch(GroupInfoService groups, BotRecordService records, AiCheckMessage text, CheckUser users,
                       TaskScheduler scheduler, AuditStatus status,
                        @Qualifier("threadPoolTaskExecutor") TaskExecutor worker) {
        this.groups = groups;
        this.records = records;
        this.text = text;
        this.users = users;
        this.scheduler = scheduler;
        this.status = status;
        this.worker = worker;
    }

    public void enqueue(AbsSender sender, Update update) {
        Message message = update.getMessage();
        if (message.getFrom() == null || !StringUtils.hasText(contentOf(message))) return;
        String group = message.getChatId().toString();
        if (!enabled(group)) {
            status.record(group, DISABLED);
            return;
        }
        String identity = message.getSenderChat() == null
                ? message.getFrom().getId().toString() : "channel:" + message.getSenderChat().getId();
        String key = group + ":" + identity;
        synchronized (batches) {
            Batch batch = batches.get(key);
            if (batch == null || (batch.updates.size() >= MAX_MESSAGES
                    && !batch.updates.containsKey(message.getMessageId()))) {
                if (pending >= MAX_PENDING_BATCHES) {
                    status.record(group, QUEUE_FULL);
                    return;
                }
                Instant now = Instant.now();
                batch = new Batch(now);
                batches.put(key, batch);
                pending++;
                Batch scheduled = batch;
                scheduler.schedule(() -> flush(sender, key, scheduled), now.plusMillis(WINDOW_MS));
            }
            batch.updates.put(message.getMessageId(), update);
            if (StringUtils.hasText(message.getMediaGroupId())) batch.album = true;
            batch.last = Instant.now();
        }
    }

    private void flush(AbsSender sender, String key, Batch batch) {
        List<Update> updates;
        synchronized (batches) {
            Instant now = Instant.now();
            Instant quiet = batch.last.plusMillis(batch.album ? 650 : QUIET_MS);
            Instant limit = batch.first.plusMillis(MAX_WINDOW_MS);
            if (batch.updates.size() < MAX_MESSAGES && now.isBefore(quiet) && now.isBefore(limit)) {
                scheduler.schedule(() -> flush(sender, key, batch), quiet.isBefore(limit) ? quiet : limit);
                return;
            }
            batches.remove(key, batch);
            pending--;
            updates = new ArrayList<>(batch.updates.values());
        }
        worker.execute(() -> {
            updates.sort(Comparator.comparing(update -> update.getMessage().getMessageId()));
            String group = updates.get(0).getMessage().getChatId().toString();
            try {
                review(sender, updates, group);
            } catch (TelegramApiException | RuntimeException e) {
                status.record(group, PROCESSING_ERROR);
                log.warn("聚合审核处理失败：group={}", group, e);
            }
        });
    }

    private void review(AbsSender sender, List<Update> updates, String group) throws TelegramApiException {
        if (!enabled(group)) {
            status.record(group, DISABLED);
            return;
        }
        Update first = updates.get(0);
        Message sample = first.getMessage();
        if (users.isGroupAdmin(sender, first)) {
            status.record(group, ADMIN);
            return;
        }
        String user = sample.getFrom().getId().toString();
        String name = sample.getFrom().getFirstName();
        List<Message> messages = updates.stream().map(Update::getMessage).collect(Collectors.toList());
        List<Integer> ids = messages.stream().map(Message::getMessageId).collect(Collectors.toList());
        List<String> lines = messages.stream().map(AiTextBatch::contentOf).collect(Collectors.toList());
        BotRecord record = records.selBotRecordByGidAndUid(group, user);
        if (record == null) {
            status.record(group, NO_RECORD);
            return;
        }
        if (!text.violationGate(sender, group, user, name, ids, record)) {
            text.reviewText(sender, group, user, name, ids, textInput(name, lines), record);
        }
    }

    private static String contentOf(Message message) {
        return message.hasText() ? message.getText() : message.getCaption();
    }

    static String combineContent(List<String> lines, int budget) {
        if (lines.isEmpty() || budget <= 0) return "";
        int separator = Math.max(0, lines.size() - 1);
        int perLine = Math.max(1, (budget - separator) / lines.size());
        return lines.stream().map(line -> line.substring(0, Math.min(perLine, line.length())))
                .collect(Collectors.joining("\n"));
    }

    private String textInput(String name, List<String> lines) {
        int budget = Math.max(1, BaseInfo.getAiMaxInputLen());
        int nameBudget = Math.min(budget / 4, name.length());
        return name.substring(0, nameBudget) + "," + combineContent(lines, budget - nameBudget - 1);
    }

    private boolean enabled(String group) {
        GroupInfoWithBLOBs settings = groups.selAllByGroupId(group);
        return settings != null && "open".equals(settings.getAiflag());
    }

    private static class Batch {
        private final Instant first;
        private Instant last;
        private boolean album;
        private final Map<Integer, Update> updates = new LinkedHashMap<>();

        private Batch(Instant first) {
            this.first = first;
            this.last = first;
        }
    }
}