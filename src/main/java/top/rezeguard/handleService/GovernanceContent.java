package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChat;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.MessageEntity;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.TextNormalizer;

import java.net.IDN;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Slf4j
@Service
public class GovernanceContent {
    private static final Pattern LINK = Pattern.compile("(?i)(?:https?://|(?<![\\w.])(?:t\\.me|telegram\\.me)/)[^\\s<>]+");
    private static final Set<String> SCRIPTS = Set.of("ARABIC", "CYRILLIC");
    private static final DefaultRedisScript<List> MATRIX = new DefaultRedisScript<>("""
            redis.replicate_commands()
            local now = redis.call('TIME')
            local ms = now[1] * 1000 + math.floor(now[2] / 1000)
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', ms - 90000)
            local prefix = ARGV[1] .. ':'
            redis.call('ZADD', KEYS[1], 'NX', ms, prefix .. ARGV[2])
            redis.call('PEXPIRE', KEYS[1], 90000)
            local users, own, distinct = {}, {}, 0
            for _, member in ipairs(redis.call('ZRANGE', KEYS[1], 0, -1)) do
                local user = string.match(member, '^([^:]+):')
                if not users[user] then
                    users[user] = true
                    distinct = distinct + 1
                end
                if user == ARGV[1] then table.insert(own, member) end
            end
            if #own > 16 then redis.call('ZREM', KEYS[1], own[1]) end
            if distinct < 3 then return {} end
            local hits = redis.call('ZRANGE', KEYS[1], 0, -1)
            redis.call('DEL', KEYS[1])
            return hits
            """, List.class);

    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final CheckUser users;
    private final GroupGuardPolicyService guard;
    private final ModerationDryRun dryRun;
    private final AuditLogService audit;
    private final ManagedSanctions sanctions;
    private final AntiRaidService raid;

    public GovernanceContent(JdbcTemplate db, StringRedisTemplate redis, CheckUser users, GroupGuardPolicyService guard,
                             ModerationDryRun dryRun, AuditLogService audit, ManagedSanctions sanctions, AntiRaidService raid) {
        this.db = db;
        this.redis = redis;
        this.users = users;
        this.guard = guard;
        this.dryRun = dryRun;
        this.audit = audit;
        this.sanctions = sanctions;
        this.raid = raid;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS governance_content (group_id BIGINT PRIMARY KEY,"
                + " links BOOLEAN NOT NULL DEFAULT FALSE, domains VARCHAR(2048) NOT NULL DEFAULT '',"
                + " matrix BOOLEAN NOT NULL DEFAULT FALSE, scripts BOOLEAN NOT NULL DEFAULT FALSE) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS governance_matrix_raid (group_id BIGINT PRIMARY KEY) ENGINE=InnoDB");
    }

    String configure(String group, long actor, String option, String value) {
        if ("matrixraid".equals(option)) {
            if (!"on".equals(value) && !"off".equals(value)) throw new IllegalArgumentException("请输入 on 或 off。");
            db.update("on".equals(value) ? "INSERT IGNORE INTO governance_matrix_raid(group_id) VALUES(?)"
                    : "DELETE FROM governance_matrix_raid WHERE group_id=?", Long.parseLong(group));
            audit.record(group, Long.toString(actor), "GOVERNANCE_SETTINGS", option + " " + value, null, null);
            return "已保存治理设置 " + option + "。";
        }
        String column = switch (option) {
            case "links", "matrix", "scripts", "domains" -> option;
            default -> throw new IllegalArgumentException("可用设置：links、matrix、scripts、domains。");
        };
        Object setting;
        if ("domains".equals(column)) {
            Set<String> domains = new LinkedHashSet<>();
            if (!"off".equals(value)) {
                for (String raw : value.split("[,\\s]+")) domains.add(domain(raw));
                if (domains.isEmpty()) throw new IllegalArgumentException("请指定域名，或输入 off 清空。");
            }
            setting = String.join(",", domains);
            if (setting.toString().length() > 2048) throw new IllegalArgumentException("域名白名单过长。");
        } else {
            if (!"on".equals(value) && !"off".equals(value)) throw new IllegalArgumentException("请输入 on 或 off。");
            setting = "on".equals(value);
        }
        db.update("INSERT INTO governance_content(group_id," + column + ") VALUES(?,?)"
                + " ON DUPLICATE KEY UPDATE " + column + "=VALUES(" + column + ")", Long.parseLong(group), setting);
        audit.record(group, Long.toString(actor), "GOVERNANCE_SETTINGS", option + " " + value, null, null);
        return "已保存治理设置 " + option + "。";
    }

    public boolean check(AbsSender sender, Update update) throws TelegramApiException {
        Message message = update.getMessage();
        if (message == null || message.getFrom() == null || Boolean.TRUE.equals(message.getFrom().getIsBot())) return false;
        String source = message.hasText() ? message.getText() : message.getCaption();
        List<MessageEntity> entities = message.hasText() ? message.getEntities() : message.getCaptionEntities();
        if (source == null || source.isBlank() || source.stripLeading().startsWith("/")) return false;
        String group = message.getChatId().toString();
        long user = message.getFrom().getId();
        var policies = db.query("SELECT links,domains,matrix,scripts FROM governance_content WHERE group_id=?",
                (rs, row) -> new Policy(rs.getBoolean(1), List.of(rs.getString(2).split(",")),
                        rs.getBoolean(3), rs.getBoolean(4)), message.getChatId());
        if (policies.isEmpty()) return false;
        Policy policy = policies.get(0);
        if (!policy.links && !policy.matrix && !policy.scripts) return false;
        if (guard.isTrusted(group, user) || users.isGroupAdmin(sender, update)) return false;
        List<String> links = urls(source, entities);
        if (policy.matrix && message.getChat().isSuperGroupChat() && message.getSenderChat() == null
                && !update.hasEditedMessage()) {
            String normalized = TextNormalizer.normalize(source);
            List<String> destinations = links.stream().map(TextNormalizer::normalize).distinct().sorted().toList();
            if (normalized.length() >= 8 && (!destinations.isEmpty() || SuperAntiAdService.matchesSolicitationIntent(normalized))
                    && matrix(sender, message, normalized + "\n" + String.join("\n", destinations))) return true;
        }
        String violation = policy.links && blockedLink(sender, message, links, policy.domains)
                ? "陌生链接或群邀请" : policy.scripts && nonTargetScript(source) ? "非目标语系刷屏" : null;
        if (violation == null) return false;
        if (dryRun.preview(message, violation, "删除消息")) return true;
        if (!Boolean.TRUE.equals(sender.execute(new DeleteMessage(group, message.getMessageId())))) return false;
        audit.record(group, Long.toString(user), "GOVERNANCE_DELETE", violation, null, message.getMessageId());
        return true;
    }

    private boolean matrix(AbsSender sender, Message message, String normalized) {
        String group = message.getChatId().toString();
        String key = "reze:matrix:{" + group + "}:" + hash(normalized);
        List<?> hits;
        try {
            hits = redis.execute(MATRIX, List.of(key),
                    message.getFrom().getId().toString(), message.getMessageId().toString());
        } catch (DataAccessException e) {
            log.warn("Redis 矩阵状态不可用：group={}", group, e);
            return false;
        }
        if (hits == null || hits.isEmpty()) return false;
        if (dryRun.preview(message, "跨账号重复广告", "删除消息并暂封 1 小时")) return true;
        int until = Math.toIntExact(Instant.now().getEpochSecond() + 3600);
        Map<Long, List<Integer>> messages = new LinkedHashMap<>();
        for (Object hit : hits) {
            String[] item = hit.toString().split(":", 2);
            messages.computeIfAbsent(Long.parseLong(item[0]), ignored -> new ArrayList<>()).add(Integer.parseInt(item[1]));
        }
        for (var entry : messages.entrySet()) {
            long user = entry.getKey();
            try {
                if (guard.isTrusted(group, user) || users.isLiveGroupAdministrator(sender, group, user)) continue;
                sanctions.apply(sender, group, user, false, until, "MATRIX_BAN", "90 秒内跨账号重复广告",
                        entry.getValue().get(0));
            } catch (TelegramApiException e) {
                log.warn("矩阵封禁未确认：group={}, user={}", group, user, e);
            }
            for (int id : entry.getValue()) deleteMatrixMessage(sender, group, user, id);
        }
        if (!db.queryForList("SELECT group_id FROM governance_matrix_raid WHERE group_id=?", Long.class,
                message.getChatId()).isEmpty()) raid.triggerForMatrix(sender, message.getChatId());
        return true;
    }

    private void deleteMatrixMessage(AbsSender sender, String group, long user, int id) {
        try {
            if (Boolean.TRUE.equals(sender.execute(new DeleteMessage(group, id)))) {
                audit.record(group, Long.toString(user), "MATRIX_DELETE", "90 秒内跨账号重复广告", null, id);
            }
        } catch (TelegramApiException e) {
            log.debug("矩阵消息无法删除：group={}, message={}", group, id, e);
        }
    }

    private boolean blockedLink(AbsSender sender, Message message, List<String> links, List<String> allowlist)
            throws TelegramApiException {
        String ownInvite = null;
        boolean checkedInvite = false;
        for (String link : links) {
            try {
                URI uri = asUri(link);
                String host = domain(uri.getHost());
                String path = uri.getPath();
                boolean telegram = Set.of("t.me", "telegram.me", "www.t.me", "www.telegram.me").contains(host);
                if (telegram && path != null && (path.startsWith("/+") || path.startsWith("/joinchat/"))) {
                    if (!checkedInvite) {
                        var chat = sender.execute(GetChat.builder().chatId(message.getChatId().toString()).build());
                        ownInvite = chat == null ? null : chat.getInviteLink();
                        checkedInvite = true;
                    }
                    if (ownInvite == null || !path.equals(asUri(ownInvite).getPath())) return true;
                    continue;
                }
                String username = message.getChat().getUserName();
                if (telegram && username != null && path != null
                        && (path.equalsIgnoreCase("/" + username)
                        || path.toLowerCase(Locale.ROOT).startsWith("/" + username.toLowerCase(Locale.ROOT) + "/"))) continue;
                if (allowlist.stream().noneMatch(domain -> host.equals(domain) || host.endsWith("." + domain))) return true;
            } catch (IllegalArgumentException e) {
                return true;
            }
        }
        return false;
    }

    static List<String> urls(String text, List<MessageEntity> entities) {
        Set<String> urls = new LinkedHashSet<>();
        if (entities != null) {
            for (MessageEntity entity : entities) {
                if ("text_link".equals(entity.getType()) && entity.getUrl() != null) urls.add(entity.getUrl());
                if ("url".equals(entity.getType()) && entity.getOffset() >= 0 && entity.getLength() > 0
                        && entity.getOffset() <= text.length() - entity.getLength()) {
                    urls.add(text.substring(entity.getOffset(), entity.getOffset() + entity.getLength()));
                }
            }
        }
        var matcher = LINK.matcher(text);
        while (matcher.find()) urls.add(matcher.group().replaceFirst("[.,;!?。，；！？)]+$", ""));
        return new ArrayList<>(urls);
    }

    static boolean nonTargetScript(String value) {
        long letters = value.codePoints().filter(Character::isLetter).count();
        if (letters < 8) return false;
        long target = value.codePoints().filter(Character::isLetter)
                .filter(cp -> SCRIPTS.contains(Character.UnicodeScript.of(cp).name())).count();
        return target * 100 >= letters * 65;
    }

    static String domain(String input) {
        if (input == null) throw new IllegalArgumentException("无效域名。");
        String host = IDN.toASCII(input.strip().replaceFirst("\\.$", ""), IDN.USE_STD3_ASCII_RULES)
                .toLowerCase(Locale.ROOT);
        if (!host.contains(".") || host.startsWith(".") || host.endsWith(".") || host.length() > 253) {
            throw new IllegalArgumentException("无效域名。");
        }
        return host;
    }

    private static URI asUri(String link) {
        URI uri = URI.create(link.contains("://") ? link : "https://" + link);
        if (!Set.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT)) || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("无效链接。");
        }
        return uri;
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Policy(boolean links, List<String> domains, boolean matrix, boolean scripts) {}
}
