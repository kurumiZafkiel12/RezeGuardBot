package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.ChatMemberUpdated;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import top.rezeguard.utils.CheckUser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class DeletedAccountCleanup {
    private static final int PAGE_SIZE = 100;
    private final Map<Long, Job> jobs = new HashMap<>();
    private final JdbcTemplate db;
    private final TaskScheduler scheduler;
    private final CheckUser permissions;
    private final GroupGuardPolicyService guard;

    public DeletedAccountCleanup(JdbcTemplate db, TaskScheduler scheduler, CheckUser permissions,
                                 GroupGuardPolicyService guard) {
        this.db = db;
        this.scheduler = scheduler;
        this.permissions = permissions;
        this.guard = guard;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS group_observed_member (group_id BIGINT NOT NULL, user_id BIGINT NOT NULL,"
                + " PRIMARY KEY(group_id,user_id)) ENGINE=InnoDB");
    }

    public void start(AbsSender sender) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                tick(sender);
            } catch (RuntimeException e) {
                log.warn("已知成员扫描暂未完成", e);
            }
        }, 400);
    }

    public void observe(ChatMemberUpdated event) {
        if (event.getChat() != null && (event.getChat().isGroupChat() || event.getChat().isSuperGroupChat())
                && AdminActionAlerts.present(event.getNewChatMember())) {
            remember(event.getChat().getId(), event.getNewChatMember().getUser());
        }
    }

    public void observe(Message message) {
        if (message.getSenderChat() == null && looksDeleted(message.getFrom())) remember(message.getChatId(), message.getFrom());
    }

    private void remember(long group, User user) {
        if (user != null && user.getId() != null && !Boolean.TRUE.equals(user.getIsBot())) {
            try {
                db.update("INSERT IGNORE INTO group_observed_member(group_id,user_id) VALUES(?,?)", group, user.getId());
            } catch (org.springframework.dao.DataAccessException e) {
                log.debug("已知成员记录暂不可用：group={}, user={}", group, user.getId(), e);
            }
        }
    }

    public boolean command(AbsSender sender, Message message) throws TelegramApiException {
        if (!message.hasText() || message.getFrom() == null) return false;
        String[] parts = message.getText().strip().split("\\s+");
        if (!CheckUser.matchesModerationCommand(parts[0], "zombies")) return false;
        long group = message.getChatId(), actor = message.getFrom().getId();
        if (!permissions.hasLivePermission(sender, message, CheckUser.Permission.RESTRICT_MEMBERS)) {
            send(sender, group, "需要本群处置成员权限。");
            return true;
        }
        if (!message.getChat().isSuperGroupChat()) {
            send(sender, group, "疑似注销账号扫描适用于超级群组。");
            return true;
        }
        if (parts.length != 1 && !(parts.length == 3 && "after".equals(parts[1]) && parts[2].matches("[0-9]{1,18}"))) {
            send(sender, group, "用法：/zombies 或 /zombies after 上次显示的成员ID。");
            return true;
        }
        long after = parts.length == 1 ? 0 : Long.parseLong(parts[2]);
        String status;
        synchronized (jobs) {
            if (jobs.containsKey(group) || jobs.size() >= 8) {
                status = "已有扫描任务，请稍后再试。";
            } else {
                var ids = db.queryForList("SELECT user_id FROM ("
                                + " SELECT user_id FROM group_observed_member WHERE group_id=? AND user_id>?"
                                + " UNION SELECT CAST(userId AS UNSIGNED) FROM botrecord WHERE groupId=?"
                                + " AND userId REGEXP '^[1-9][0-9]{0,17}$' AND CAST(userId AS UNSIGNED)>?"
                                + " ) AS known ORDER BY user_id LIMIT 101",
                        Long.class, group, after, Long.toString(group), after);
                if (ids.isEmpty()) {
                    status = "没有可扫描的已知成员。";
                } else {
                    long next = ids.size() > PAGE_SIZE ? ids.get(PAGE_SIZE - 1) : 0;
                    jobs.put(group, new Job(group, actor, List.copyOf(ids.subList(0, Math.min(PAGE_SIZE, ids.size()))), next));
                    status = "正在限速扫描本批已知成员，结果会私聊发给你。";
                }
            }
        }
        send(sender, group, status);
        return true;
    }

    public void callback(AbsSender sender, Update update) throws TelegramApiException {
        sender.execute(AnswerCallbackQuery.builder().callbackQueryId(update.getCallbackQuery().getId())
                .text("旧清理按钮已停用。请用 /zombies 重新扫描，再在群成员列表核对。").showAlert(true).build());
    }

    private void tick(AbsSender sender) {
        Job job = null;
        synchronized (jobs) {
            long time = millis();
            for (Job candidate : jobs.values()) {
                if (candidate.nextAt <= time && (job == null || candidate.nextAt < job.nextAt)) job = candidate;
            }
        }
        if (job == null) return;
        try {
            scan(sender, job);
            job.failures = 0;
        } catch (TelegramApiRequestException e) {
            Integer retry = e.getParameters() == null ? null : e.getParameters().getRetryAfter();
            if (Integer.valueOf(429).equals(e.getErrorCode())) {
                long release = millis() + 1000L * (retry == null ? 5 : Math.max(1, retry));
                synchronized (jobs) {
                    jobs.values().forEach(value -> value.nextAt = Math.max(value.nextAt, release));
                }
                return;
            }
            skipOrRetry(job, Integer.valueOf(400).equals(e.getErrorCode()) || Integer.valueOf(403).equals(e.getErrorCode()));
        } catch (TelegramApiException e) {
            skipOrRetry(job, false);
        }
    }

    private void scan(AbsSender sender, Job job) throws TelegramApiException {
        if (job.index < job.ids.size()) {
            long user = job.ids.get(job.index);
            if (candidate(sender, job.group, user)) job.matches.add(user);
            step(job);
            return;
        }
        if (!permissions.hasLivePermission(sender, Long.toString(job.group), job.actor, CheckUser.Permission.RESTRICT_MEMBERS)) {
            remove(job);
            return;
        }
        String result = "群 " + job.group + " · 扫描了 " + job.ids.size() + " 个已知成员 ID。";
        if (job.skipped > 0) result += " 有 " + job.skipped + " 个无法核验。";
        if (job.matches.isEmpty()) {
            result += " 未发现疑似注销账号。";
        } else {
            result += "\n符合 Deleted Account 特征的候选有 " + job.matches.size()
                    + " 个。请在群成员列表核对并手动处理。\n"
                    + String.join(", ", job.matches.stream().map(String::valueOf).toList());
        }
        try {
            send(sender, job.actor, result + next(job));
        } catch (TelegramApiRequestException e) {
            if (!Integer.valueOf(403).equals(e.getErrorCode()) && !Integer.valueOf(400).equals(e.getErrorCode())) throw e;
            send(sender, job.group, "无法私聊发送扫描结果。请先向 Bot 发送 /start，再重新扫描。");
        }
        remove(job);
    }

    private boolean candidate(AbsSender sender, long group, long user) throws TelegramApiException {
        if (guard.isTrusted(Long.toString(group), user)) return false;
        ChatMember member = sender.execute(GetChatMember.builder().chatId(Long.toString(group)).userId(user).build());
        return AdminActionAlerts.present(member) && ("member".equals(member.getStatus()) || "restricted".equals(member.getStatus()))
                && looksDeleted(member.getUser());
    }

    static boolean looksDeleted(User user) {
        return user != null && !Boolean.TRUE.equals(user.getIsBot()) && "Deleted Account".equals(user.getFirstName())
                && (user.getLastName() == null || user.getLastName().isBlank())
                && (user.getUserName() == null || user.getUserName().isBlank());
    }

    private void skipOrRetry(Job job, boolean permanent) {
        if (permanent || ++job.failures >= 3) {
            if (job.index >= job.ids.size()) {
                remove(job);
                return;
            }
            job.skipped++;
            step(job);
            job.failures = 0;
        } else {
            job.nextAt = millis() + 2000;
        }
    }

    private void remove(Job job) {
        synchronized (jobs) { jobs.remove(job.group, job); }
    }

    private static void step(Job job) {
        job.index++;
        job.nextAt = millis() + 400;
    }

    private static String next(Job job) {
        return job.next == 0 ? "" : "\n下一批：/zombies after " + job.next;
    }

    private static long millis() { return System.currentTimeMillis(); }

    private static void send(AbsSender sender, long group, String text) throws TelegramApiException {
        sender.execute(SendMessage.builder().chatId(Long.toString(group)).text(text).build());
    }

    private static final class Job {
        final long group, actor, next;
        final List<Long> ids;
        final List<Long> matches = new ArrayList<>();
        long nextAt = millis();
        int index, skipped, failures;

        Job(long group, long actor, List<Long> ids, long next) {
            this.group = group;
            this.actor = actor;
            this.ids = ids;
            this.next = next;
        }
    }
}
