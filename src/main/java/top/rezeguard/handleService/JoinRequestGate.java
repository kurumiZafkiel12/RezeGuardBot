package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.ChatJoinRequest;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.GlobalBanService;
import top.rezeguard.sqlService.GroupInfoService;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Service
public class JoinRequestGate {
    private static final String FIELDS = "group_id,request_id,user_id,dm_id,a,b,expires_at,state,first_name,last_name";
    private final JdbcTemplate db;
    private final GroupResources settings;
    private final JoinRequestInbox inbox;
    private final GlobalBanService bans;
    private final GroupInfoService groups;
    private final AuditLogService audit;
    private final TaskScheduler scheduler;

    public JoinRequestGate(JdbcTemplate db, GroupResources settings, JoinRequestInbox inbox, GlobalBanService bans,
                           GroupInfoService groups, AuditLogService audit, TaskScheduler scheduler) {
        this.db = db;
        this.settings = settings;
        this.inbox = inbox;
        this.bans = bans;
        this.groups = groups;
        this.audit = audit;
        this.scheduler = scheduler;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS join_request_gate (group_id BIGINT NOT NULL, request_id BIGINT NOT NULL,"
                + " user_id BIGINT NOT NULL, dm_id BIGINT NOT NULL, a INT NOT NULL, b INT NOT NULL,"
                + " expires_at BIGINT NOT NULL, state VARCHAR(12) NOT NULL, next_at BIGINT NOT NULL,"
                + " first_name VARCHAR(128) NOT NULL, last_name VARCHAR(128) NOT NULL,"
                + " PRIMARY KEY(group_id,request_id), KEY gate_work(next_at)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
    }

    public void queue(ChatJoinRequest event, Integer updateId) {
        if (event.getChat() == null || event.getChat().getId() == null || event.getUser() == null || event.getDate() == null
                || updateId == null || !(event.getChat().isGroupChat() || event.getChat().isSuperGroupChat())) return;
        long group = event.getChat().getId();
        if (!settings.entryEnabled(group)) return;
        long request = JoinRequestInbox.revision(event.getDate(), updateId);
        Long dm = event.getUserChatId();
        int a = ThreadLocalRandom.current().nextInt(2, 9), b = ThreadLocalRandom.current().nextInt(2, 9);
        db.update("INSERT IGNORE INTO join_request_gate(group_id,request_id,user_id,dm_id,a,b,expires_at,state,next_at,first_name,last_name)"
                + " VALUES(?,?,?,?,?,?,?,'screen',?,?,?)", group, request, event.getUser().getId(),
                dm == null ? 0L : dm, a, b, event.getDate() + 240L, now(),
                boundedName(event.getUser().getFirstName()), boundedName(event.getUser().getLastName()));
    }

    public void start(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                var due = db.query("SELECT " + FIELDS + " FROM join_request_gate"
                        + " WHERE next_at<=? AND state<>'done' ORDER BY next_at LIMIT 8", this::read, now());
                for (Challenge challenge : due) {
                    try {
                        advance(sender, challenge);
                    } catch (RuntimeException | TelegramApiException e) {
                        db.update("UPDATE join_request_gate SET next_at=? WHERE group_id=? AND request_id=? AND state=?",
                                now() + 10, challenge.group, challenge.request, challenge.state);
                        log.warn("门外申请处理暂未确认：group={}, request={}", challenge.group, challenge.request);
                    }
                }
                db.update("DELETE FROM join_request_gate WHERE state='done' AND expires_at<? LIMIT 100", now() - 86400);
            } catch (RuntimeException e) {
                log.warn("门外申请队列读取失败", e);
            }
        }, 2000);
    }

    private void advance(AbsSender sender, Challenge challenge) throws TelegramApiException {
        JoinRequestInbox.Request request = inbox.find(challenge.group, challenge.request);
        if (request == null || !JoinRequestInbox.awaiting(request.state) || !settings.entryEnabled(challenge.group)) {
            transition(challenge, "done", 0);
            return;
        }
        if ("verified".equals(challenge.state) || "denied".equals(challenge.state)) {
            Long bot = BaseInfo.getBotId();
            if (bot == null) return;
            inbox.decide(sender, challenge.group, challenge.request, bot, "verified".equals(challenge.state));
            transition(challenge, challenge.state, now() + 10);
            return;
        }
        if (challenge.expires <= now()) {
            reject(challenge, "私聊验证过期或风控未确认");
            return;
        }
        if (!"screen".equals(challenge.state)) return;
        String user = Long.toString(challenge.user);
        if (bans.lookupGlobalBan(user) != null) {
            reject(challenge, "命中跨群黑名单");
            return;
        }
        var config = groups.selAllByGroupId(Long.toString(challenge.group));
        if (NewMemberIntoGroup.matchNameRule(config, challenge.first, challenge.last) != null) {
            reject(challenge, "命中违规昵称规则");
            return;
        }
        switch (bans.checkCas(user)) {
            case BANNED -> reject(challenge, "命中 CAS 名单");
            case UNAVAILABLE -> transition(challenge, "screen", Math.min(challenge.expires, now() + 15));
            case NOT_LISTED -> prompt(sender, challenge);
        }
    }

    private void prompt(AbsSender sender, Challenge challenge) throws TelegramApiException {
        if (challenge.dm <= 0) {
            reject(challenge, "Telegram 未提供私聊验证地址");
            return;
        }
        int answer = challenge.a + challenge.b;
        List<Integer> choices = new ArrayList<>(List.of(answer - 2, answer, answer + 3));
        Collections.shuffle(choices);
        var buttons = choices.stream().map(choice -> GovernanceCallbacks.callback(Integer.toString(choice),
                "p2join:" + challenge.group + ":" + challenge.request + ":" + choice)).toList();
        if (sender.execute(SendMessage.builder().chatId(Long.toString(challenge.dm))
                .text("入群验证 · 群 " + challenge.group + "\n请在申请过期前选择 "
                        + challenge.a + " + " + challenge.b + " 的结果。")
                .replyMarkup(GovernanceCallbacks.buttons(buttons)).build()) != null) {
            transition(challenge, "prompt", challenge.expires);
        } else {
            transition(challenge, "screen", Math.min(challenge.expires, now() + 10));
        }
    }

    public void callback(AbsSender sender, Update update) throws TelegramApiException {
        var query = update.getCallbackQuery();
        String reply = "验证已失效或与你无关。";
        String[] tokens = query.getData().split(":", -1);
        if (tokens.length == 4 && tokens[1].matches("-[0-9]{1,18}")
                && tokens[2].matches("[0-9]{1,19}") && tokens[3].matches("[0-9]{1,2}")) {
            try {
                long group = Long.parseLong(tokens[1]), request = Long.parseLong(tokens[2]);
                var challenge = db.query("SELECT " + FIELDS + " FROM join_request_gate WHERE group_id=? AND request_id=?",
                        rs -> rs.next() ? read(rs, 0) : null, group, request);
                if (challenge != null && query.getFrom() != null && Objects.equals(query.getFrom().getId(), challenge.user)
                        && query.getMessage() != null && Objects.equals(query.getMessage().getChatId(), challenge.dm)
                        && "prompt".equals(challenge.state) && challenge.expires > now() && settings.entryEnabled(group)) {
                    if (challenge.a + challenge.b == Integer.parseInt(tokens[3])) {
                        if (transition(challenge, "verified", now())) reply = "验证通过，正在批准申请。";
                    } else if (reject(challenge, "私聊验证答案错误")) {
                        reply = "验证未通过，申请将被拒绝。";
                    }
                }
            } catch (NumberFormatException e) {
                log.debug("门外验证按钮参数无效");
            }
        }
        sender.execute(AnswerCallbackQuery.builder().callbackQueryId(query.getId()).text(reply).showAlert(true).build());
    }

    private boolean reject(Challenge challenge, String reason) {
        if (!transition(challenge, "denied", now())) return false;
        audit.record(Long.toString(challenge.group), Long.toString(challenge.user), "JOIN_GATE_REJECTED", reason, null, null);
        return true;
    }

    private boolean transition(Challenge challenge, String state, long next) {
        return db.update("UPDATE join_request_gate SET state=?,next_at=? WHERE group_id=? AND request_id=? AND state=?",
                state, next, challenge.group, challenge.request, challenge.state) == 1;
    }

    private Challenge read(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Challenge(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                rs.getInt(5), rs.getInt(6), rs.getLong(7), rs.getString(8), rs.getString(9), rs.getString(10));
    }

    private static long now() { return Instant.now().getEpochSecond(); }
    private static String boundedName(String name) {
        return name == null ? "" : name.codePoints().limit(128)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    private record Challenge(long group, long request, long user, long dm, int a, int b, long expires, String state,
                             String first, String last) {}
}
