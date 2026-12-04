package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.ApproveChatJoinRequest;
import org.telegram.telegrambots.meta.api.methods.groupadministration.DeclineChatJoinRequest;
import org.telegram.telegrambots.meta.api.objects.ChatJoinRequest;
import org.telegram.telegrambots.meta.api.objects.ChatMemberUpdated;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.utils.CheckUser;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

@Slf4j
@Service
public class JoinRequestInbox {
    static final int PAGE_SIZE = 8;
    private static final int DECISION_LEASE_SECONDS = 120;
    private static final String FIELDS = "request_id,user_id,requested_at,display_name,invite_name,state,actor,lease_until";
    private final Object[] locks = IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();
    private final JdbcTemplate db;
    private final CheckUser permissions;
    private final AuditLogService audit;
    @Autowired private GroupResources community;

    public JoinRequestInbox(JdbcTemplate db, CheckUser permissions, AuditLogService audit) {
        this.db = db;
        this.permissions = permissions;
        this.audit = audit;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS join_request_inbox (group_id BIGINT NOT NULL, user_id BIGINT NOT NULL,"
                + " request_id BIGINT NOT NULL, requested_at BIGINT NOT NULL, display_name VARCHAR(128) NOT NULL,"
                + " invite_name VARCHAR(64) NOT NULL, state VARCHAR(16) NOT NULL, actor BIGINT,"
                + " updated_at BIGINT NOT NULL, lease_until BIGINT NOT NULL DEFAULT 0,"
                + " PRIMARY KEY(group_id,user_id), UNIQUE KEY join_request_revision(group_id,request_id),"
                + " KEY join_request_queue(group_id,state,request_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
    }

    public void record(ChatJoinRequest event, Integer updateId) {
        if (event.getChat() == null || !(event.getChat().isGroupChat() || event.getChat().isSuperGroupChat())
                || event.getUser() == null || event.getDate() == null || event.getDate() <= 0 || updateId == null) return;
        long group = event.getChat().getId(), user = event.getUser().getId();
        long received = revision(event.getDate(), updateId);
        String name = bounded((event.getUser().getFirstName() == null ? "" : event.getUser().getFirstName())
                + (event.getUser().getLastName() == null ? "" : " " + event.getUser().getLastName()), 128);
        String source = event.getInviteLink() == null ? "来源未提供"
                : bounded(event.getInviteLink().getName(), 64);
        if (event.getInviteLink() != null && source.isEmpty()) source = "未命名邀请链接";
        synchronized (lock(group, user)) {
            db.update("INSERT INTO join_request_inbox(group_id,user_id,request_id,requested_at,display_name,invite_name,state,updated_at)"
                            + " VALUES(?,?,?,?,?,?,'pending',?) ON DUPLICATE KEY UPDATE"
                            + " requested_at=IF(VALUES(request_id)>request_id,VALUES(requested_at),requested_at),"
                            + " display_name=IF(VALUES(request_id)>request_id,VALUES(display_name),display_name),"
                            + " invite_name=IF(VALUES(request_id)>request_id,VALUES(invite_name),invite_name),"
                            + " state=IF(VALUES(request_id)>request_id,'pending',state),"
                            + " actor=IF(VALUES(request_id)>request_id,NULL,actor),"
                            + " updated_at=IF(VALUES(request_id)>request_id,VALUES(updated_at),updated_at),"
                            + " lease_until=IF(VALUES(request_id)>request_id,0,lease_until),"
                            + " request_id=GREATEST(request_id,VALUES(request_id))",
                    group, user, received, event.getDate(), name, source, now());
        }
    }

    public void closeOnJoin(ChatMemberUpdated event, Integer updateId) {
        if (event.getDate() == null || event.getDate() <= 0 || updateId == null) return;
        long group = event.getChat().getId(), user = event.getNewChatMember().getUser().getId();
        synchronized (lock(group, user)) {
            db.update("UPDATE join_request_inbox SET state='closed',updated_at=?"
                            + " WHERE group_id=? AND user_id=? AND state='pending' AND request_id<?",
                    now(), group, user, revision(event.getDate(), updateId));
        }
    }

    String permissionIssue(AbsSender sender, long group, long actor) {
        String chat = Long.toString(group);
        if (!permissions.hasLivePermission(sender, chat, actor, CheckUser.Permission.INVITE_USERS)) {
            return "当前账号没有该群的邀请成员权限，或暂时无法核验。";
        }
        Long bot = botId();
        return bot != null && permissions.hasLivePermission(sender, chat, bot, CheckUser.Permission.INVITE_USERS)
                ? null : "Reze 需要该群的邀请成员权限，才能接收入群申请并执行审批。";
    }

    Long botId() {
        return BaseInfo.getBotId();
    }

    List<Request> list(long group, boolean closed, long before) {
        return db.query("SELECT " + FIELDS + " FROM join_request_inbox WHERE group_id=? AND request_id<?"
                        + (closed ? " AND state IN ('approved','declined','closed')" : " AND state IN ('pending','approving','declining')")
                        + " ORDER BY request_id DESC LIMIT ?", this::read, group, before, PAGE_SIZE + 1);
    }

    Request find(long group, long requestId) {
        List<Request> rows = db.query("SELECT " + FIELDS + " FROM join_request_inbox WHERE group_id=? AND request_id=?",
                this::read, group, requestId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    String decide(AbsSender sender, long group, long requestId, long actor, boolean approve) {
        Request selected = find(group, requestId);
        if (selected == null) return "这条申请已更新或不存在，请刷新队列。";
        synchronized (lock(group, selected.user)) {
            if (approve && community != null && community.entryEnabled(group)
                    && !Boolean.TRUE.equals(db.query("SELECT state FROM join_request_gate WHERE group_id=? AND request_id=?",
                    rs -> rs.next() && "verified".equals(rs.getString(1)), group, requestId))) {
                return "申请者尚未通过门外风控和私聊验证。";
            }
            String processing = approve ? "approving" : "declining";
            Request current = find(group, requestId);
            if (current == null) return "这条申请已更新或不存在，请刷新队列。";
            boolean firstAttempt = "pending".equals(current.state);
            if (!firstAttempt && !processing.equals(current.state)) {
                return "申请已处理或有审批结果待确认，请刷新后查看。";
            }
            long time = now();
            long lease = time + DECISION_LEASE_SECONDS;
            if (db.update("UPDATE join_request_inbox SET state=?,actor=?,updated_at=?,lease_until=?"
                            + " WHERE group_id=? AND request_id=? AND state=? AND lease_until<=?",
                    processing, actor, time, lease, group, requestId, current.state, time) != 1) {
                return "申请已更新、已处理或有审批结果待确认，请刷新后查看。";
            }
            String state;
            try {
                boolean confirmed = approve
                        ? Boolean.TRUE.equals(sender.execute(ApproveChatJoinRequest.builder()
                                .chatId(Long.toString(group)).userId(selected.user).build()))
                        : Boolean.TRUE.equals(sender.execute(DeclineChatJoinRequest.builder()
                                .chatId(Long.toString(group)).userId(selected.user).build()));
                if (!confirmed) {
                    release(group, requestId, processing, lease, false);
                    return "Telegram 未确认结果，可重试同一操作。";
                }
                state = approve ? "approved" : "declined";
            } catch (TelegramApiRequestException e) {
                if (!alreadyResolved(e)) {
                    boolean rejected = Integer.valueOf(400).equals(e.getErrorCode())
                            || Integer.valueOf(403).equals(e.getErrorCode());
                    boolean reset = rejected && firstAttempt;
                    release(group, requestId, processing, lease, reset);
                    return reset ? "Telegram 拒绝本次操作，申请仍待处理。请检查 Bot 权限。"
                            : "Telegram 未确认结果，可重试同一操作。";
                }
                state = "closed";
            } catch (TelegramApiException e) {
                release(group, requestId, processing, lease, false);
                log.warn("入群审批结果待确认 group={} request={}", group, requestId);
                return "暂时无法确认结果，可重试同一操作。";
            }

            if (db.update("UPDATE join_request_inbox SET state=?,updated_at=?,lease_until=0"
                            + " WHERE group_id=? AND request_id=? AND state=? AND lease_until=?",
                    state, now(), group, requestId, processing, lease) != 1) {
                return "申请记录已更新，请重新打开队列。";
            }
            String result = label(state);
            audit.record(Long.toString(group), Long.toString(selected.user), "JOIN_REQUEST_DECIDED",
                    result + "，操作者 " + actor + "，申请 #" + requestId, null, null);
            return result;
        }
    }

    private void release(long group, long request, String state, long lease, boolean reset) {
        db.update("UPDATE join_request_inbox SET state=?,updated_at=?,lease_until=0"
                        + " WHERE group_id=? AND request_id=? AND state=? AND lease_until=?",
                reset ? "pending" : state, now(), group, request, state, lease);
    }

    private static boolean alreadyResolved(TelegramApiRequestException e) {
        if (!Integer.valueOf(400).equals(e.getErrorCode()) || e.getApiResponse() == null) return false;
        String error = e.getApiResponse().toLowerCase(Locale.ROOT);
        return error.contains("hide_requester_missing") || error.contains("user_already_participant")
                || error.contains("chat join request not found") || error.contains("user is already a participant");
    }

    static String label(String state) {
        switch (state) {
            case "approving": return "批准结果待确认";
            case "declining": return "拒绝结果待确认";
            case "approved": return "已批准";
            case "declined": return "已拒绝";
            case "closed": return "申请已不在 Telegram 待审列表";
            default: return "待审批";
        }
    }

    static boolean awaiting(String state) {
        return "pending".equals(state) || "approving".equals(state) || "declining".equals(state);
    }

    private Request read(ResultSet rs, int row) throws SQLException {
        return new Request(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getObject(7, Long.class), rs.getLong(8));
    }

    private Object lock(long group, long user) {
        return locks[Math.floorMod(Long.hashCode(group) * 31 + Long.hashCode(user), locks.length)];
    }

    private static String bounded(String text, int max) {
        return text == null ? "" : text.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]+", " ").trim().codePoints().limit(max)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    // Telegram timestamps order events across long inactive periods, when the update sequence may restart.
    static long revision(int date, int updateId) {
        return ((long) date << 32) | Integer.toUnsignedLong(updateId);
    }

    static long now() {
        return Instant.now().getEpochSecond();
    }

    static final class Request {
        final long id, user, requestedAt, leaseUntil;
        final String name, source, state;
        final Long actor;

        Request(long id, long user, long requestedAt, String name, String source, String state, Long actor, long leaseUntil) {
            this.id = id;
            this.user = user;
            this.requestedAt = requestedAt;
            this.name = name;
            this.source = source;
            this.state = state;
            this.actor = actor;
            this.leaseUntil = leaseUntil;
        }
    }
}
