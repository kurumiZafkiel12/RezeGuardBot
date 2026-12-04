package top.rezeguard.handleService;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.methods.groupadministration.SetChatPermissions;
import org.telegram.telegrambots.meta.api.objects.ChatPermissions;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.util.Iterator;
import java.util.List;
import java.util.stream.IntStream;

@Service
public class GroupChatLock {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Object[] locks = IntStream.range(0, 32).mapToObj(i -> new Object()).toArray();

    public GroupChatLock(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS group_p0_chat_lock (group_id BIGINT PRIMARY KEY,"
                + " previous_permissions TEXT NOT NULL, state VARCHAR(12) NOT NULL) ENGINE=InnoDB");
    }

    Result change(AbsSender sender, String group, boolean lock) throws TelegramApiException {
        long id = Long.parseLong(group);
        synchronized (locks[Math.floorMod(Long.hashCode(id), locks.length)]) {
            ChatPermissions current = sender.execute(GetChat.builder().chatId(group).build()).getPermissions();
            if (current == null) return new Result(false, "无法读取本群默认权限。");
            List<Saved> rows = db.query("SELECT previous_permissions,state FROM group_p0_chat_lock WHERE group_id=?",
                    (rs, row) -> new Saved(rs.getString(1), rs.getString(2)), id);
            if (rows.isEmpty()) {
                if (!lock) return new Result(false, "本群没有由 Reze 保存的锁群记录。");
                if (same(current, locked(current))) return new Result(false, "本群当前已限制全员发送。");
                String previous = json.valueToTree(current).toString();
                if (db.update("INSERT IGNORE INTO group_p0_chat_lock(group_id,previous_permissions,state)"
                        + " VALUES(?,?,'locking')", id, previous) != 1) return new Result(false, "群权限操作进行中，请重试。");
                rows = List.of(new Saved(previous, "locking"));
            }
            Saved saved = rows.get(0);
            ChatPermissions original;
            try {
                original = json.readValue(saved.permissions, ChatPermissions.class);
            } catch (java.io.IOException e) {
                return new Result(false, "无法读取先前的群权限，请检查数据库记录。");
            }
            ChatPermissions expected = locked(original);
            if (lock) {
                if ("unlocking".equals(saved.state)) return new Result(false, "解锁尚待确认，请先重试 /unlockall。");
                if (!same(current, expected)) {
                    if (!"locking".equals(saved.state) || !same(current, original)) {
                        return new Result(false, "群权限已由其他操作调整，请先在 Telegram 核对。");
                    }
                    if (!apply(sender, group, expected)) return new Result(false, "锁群未获确认，可重试 /lockall。");
                }
                db.update("UPDATE group_p0_chat_lock SET state='locked' WHERE group_id=? AND state='locking'", id);
                return new Result(!"locked".equals(saved.state), "群默认发言权限已锁定。");
            }

            if (!same(current, expected) && !same(current, original)) {
                return new Result(false, "群权限已由其他操作调整，请先在 Telegram 核对。");
            }
            if (same(current, original) && "locking".equals(saved.state)) {
                return new Result(false, "锁群结果待确认，请先重试 /lockall。");
            }
            db.update("UPDATE group_p0_chat_lock SET state='unlocking' WHERE group_id=?", id);
            if (!same(current, original) && !apply(sender, group, original)) {
                return new Result(false, "恢复未获确认，权限快照已保留。可重试 /unlockall。");
            }
            db.update("DELETE FROM group_p0_chat_lock WHERE group_id=? AND state='unlocking'", id);
            return new Result(true, "已恢复锁群前的默认权限。");
        }
    }

    private boolean apply(AbsSender sender, String group, ChatPermissions permissions) throws TelegramApiException {
        return Boolean.TRUE.equals(sender.execute(SetChatPermissions.builder().chatId(group)
                .permissions(permissions).useIndependentChatPermissions(true).build()));
    }

    private boolean same(ChatPermissions a, ChatPermissions b) {
        JsonNode left = json.valueToTree(a), right = json.valueToTree(b);
        Iterator<String> fields = left.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if ("can_send_media_messages".equals(field)) continue;
            if (left.path(field).asBoolean() != right.path(field).asBoolean()) return false;
        }
        fields = right.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!"can_send_media_messages".equals(field) && !left.has(field) && right.path(field).asBoolean()) return false;
        }
        return true;
    }

    private ChatPermissions locked(ChatPermissions current) {
        ChatPermissions permissions = ChatPermissions.builder()
                .canChangeInfo(current.getCanChangeInfo()).canInviteUsers(current.getCanInviteUsers())
                .canPinMessages(current.getCanPinMessages()).canManageTopics(current.getCanManageTopics())
                .canSendMessages(false).canSendAudios(false).canSendDocuments(false).canSendPhotos(false)
                .canSendVideos(false).canSendVideoNotes(false).canSendVoiceNotes(false).canSendPolls(false)
                .canSendOtherMessages(false).canAddWebPagePreviews(false).build();
        return permissions;
    }

    private static final class Saved {
        final String permissions, state;

        Saved(String permissions, String state) {
            this.permissions = permissions;
            this.state = state;
        }
    }

    static final class Result {
        final boolean changed;
        final String message;

        Result(boolean changed, String message) {
            this.changed = changed;
            this.message = message;
        }
    }
}
