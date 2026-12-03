package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.MessageEntity;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.utils.aiMessageCheck.AuditStatus;
import top.rezeguard.utils.CheckUser;

import java.net.IDN;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
public class ModerationRules {
    private static final Pattern DOMAIN = Pattern.compile(
            "(?<![\\p{L}\\p{N}@._-])(?:https?://)?((?:[\\p{L}\\p{N}](?:[\\p{L}\\p{N}-]*[\\p{L}\\p{N}])?\\.)+[\\p{L}]{2,63})(?![\\p{L}\\p{N}._-])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ACCOUNT = Pattern.compile("(?<![\\p{L}\\p{N}._@])@[a-z0-9_]{4,32}(?![a-z0-9_])");
    private static final Pattern HTTP_URL = Pattern.compile("https?://[^\\s<>\"，。！？、]+");
    private static final DefaultRedisScript<Long> DUPLICATE_TRACKER = new DefaultRedisScript<>(
            "local new = redis.call('EXISTS', KEYS[1]) == 0; redis.call('SADD', KEYS[1], ARGV[1]); "
                    + "if new then redis.call('EXPIRE', KEYS[1], 90) end; return redis.call('SCARD', KEYS[1]);", Long.class);
    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final AuditLogService audit;
    private final AuditStatus status;
    private final CheckUser users;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private GroupGuardPolicyService guardPolicy;
    @Autowired private ModerationDryRun dryRun;

    public ModerationRules(JdbcTemplate db, StringRedisTemplate redis, AuditLogService audit, AuditStatus status, CheckUser users) {
        this.db = db;
        this.redis = redis;
        this.audit = audit;
        this.status = status;
        this.users = users;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS moderation_policy (group_id BIGINT PRIMARY KEY,"
                + " mode VARCHAR(12) NOT NULL, duplicates BOOLEAN NOT NULL DEFAULT FALSE) ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS moderation_rule (id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + " group_id BIGINT NOT NULL, kind VARCHAR(16) NOT NULL, value VARCHAR(160) NOT NULL,"
                + " UNIQUE KEY moderation_rule_value(group_id,kind,value)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
                + " COLLATE=utf8mb4_bin");
    }

    public Policy policy(String group) {
        List<Policy> rows = db.query("SELECT mode,duplicates FROM moderation_policy WHERE group_id=?",
                (rs, row) -> new Policy("observe".equals(rs.getString(1)), rs.getBoolean(2)), Long.parseLong(group));
        return rows.isEmpty() ? new Policy(false, false) : rows.get(0);
    }

    public boolean observing(String group) {
        return policy(group).observe;
    }

    public void setMode(String group, long actor, boolean observe) {
        String mode = observe ? "observe" : "enforce";
        db.update("INSERT INTO moderation_policy(group_id,mode) VALUES(?,?) ON DUPLICATE KEY UPDATE mode=?",
                Long.parseLong(group), mode, mode);
        audit.record(group, Long.toString(actor), "RULE_SETTINGS", "文字规则模式：" + mode, null, null);
    }

    public void setDuplicates(String group, long actor, boolean enabled) {
        db.update("INSERT INTO moderation_policy(group_id,mode,duplicates) VALUES(?,'enforce',?)"
                + " ON DUPLICATE KEY UPDATE duplicates=?", Long.parseLong(group), enabled, enabled);
        audit.record(group, Long.toString(actor), "RULE_SETTINGS", "重复广告检测：" + enabled, null, null);
    }

    public List<Rule> list(String group) {
        return db.query("SELECT id,kind,value FROM moderation_rule WHERE group_id=? ORDER BY id LIMIT 30",
                (rs, row) -> new Rule(rs.getLong(1), rs.getString(2), rs.getString(3)), Long.parseLong(group));
    }

    public synchronized boolean add(String group, long actor, String kind, String raw) {
        String value = validate(kind, raw);
        if (list(group).size() >= 30) throw new IllegalArgumentException("每群最多 30 条文字规则。");
        boolean added = db.update("INSERT IGNORE INTO moderation_rule(group_id,kind,value) VALUES(?,?,?)",
                Long.parseLong(group), kind, value) == 1;
        if (added) audit.record(group, Long.toString(actor), "RULE_SETTINGS", "新增 " + kind + " 规则", null, null);
        return added;
    }

    public boolean remove(String group, long actor, long id) {
        boolean removed = db.update("DELETE FROM moderation_rule WHERE group_id=? AND id=?", Long.parseLong(group), id) == 1;
        if (removed) audit.record(group, Long.toString(actor), "RULE_SETTINGS", "删除规则 #" + id, null, null);
        return removed;
    }

    public boolean check(AbsSender sender, Update update) {
        Message message = update.getMessage();
        if (message.getFrom() == null) return false;
        String group = message.getChatId().toString();
        if (guardPolicy != null && guardPolicy.isTrusted(group, message.getFrom().getId())) return false;
        String body = normalize(message.hasText() ? message.getText() : message.getCaption());
        if (body.isEmpty()) return false;
        Policy policy = policy(group);
        List<Rule> rules = list(group);
        if (rules.isEmpty() && !policy.duplicates) return false;
        List<String> domains = domains(body);
        List<String> linkedAccounts = new ArrayList<>();
        List<MessageEntity> entities = message.hasText() ? message.getEntities() : message.getCaptionEntities();
        if (entities != null) {
            for (MessageEntity entity : entities) {
                if ("text_link".equals(entity.getType())) {
                    String host = linkHost(entity.getUrl());
                    if (host != null) domains.add(host);
                    String account = linkedAccount(entity.getUrl());
                    if (account != null) linkedAccounts.add(account);
                }
            }
        }
        List<String> accounts = accounts(body);
        accounts.addAll(linkedAccounts);
        String match = firstMatch(rules, body, domains, accounts);
        boolean duplicateCandidate = match == null && policy.duplicates && body.length() >= 20
                && hasUnapprovedLink(rules, accounts, domains);
        if (match == null && !duplicateCandidate) return false;
        try {
            if (users.isGroupAdmin(sender, update)) return false;
        } catch (TelegramApiException e) {
            log.debug("无法核实文字规则的管理员豁免：group={}", group);
            return false;
        }
        if (duplicateCandidate && seenAcrossMembers(group, message.getFrom().getId(), body)) match = "重复引流文字";
        if (match == null) return false;
        String user = message.getFrom().getId().toString();
        if (policy.observe) {
            observed(group, user, message.getMessageId(), match);
            return false;
        }
        if (dryRun != null && dryRun.preview(message, "文字规则 · " + match, "删除消息")) {
            status.record(group, AuditStatus.Outcome.OBSERVED);
            return true;
        }
        try {
            if (Boolean.TRUE.equals(sender.execute(new DeleteMessage(group, message.getMessageId())))) {
                status.record(group, AuditStatus.Outcome.DELETED);
                audit.record(group, user, "RULE_DELETE", match, null, message.getMessageId());
                return true;
            }
        } catch (TelegramApiException e) {
            log.warn("文字规则删除失败：group={}, message={}", group, message.getMessageId());
        }
        status.record(group, AuditStatus.Outcome.DELETE_ERROR);
        audit.record(group, user, "RULE_FAILED", match, null, message.getMessageId());
        return false;
    }

    public void observed(String group, String user, Integer message, String reason) {
        status.record(group, AuditStatus.Outcome.OBSERVED);
        audit.record(group, user, "RULE_OBSERVED", reason, null, message);
    }

    public String preview(String group, String input) {
        String text = normalize(input);
        return firstMatch(list(group), text, domains(text));
    }

    private static boolean hasUnapprovedLink(List<Rule> rules, List<String> accounts, List<String> domains) {
        return domains.stream().anyMatch(host -> !allowedHost(rules, host))
                || accounts.stream().anyMatch(account -> !allowedAccount(rules, account));
    }

    private static boolean allowedHost(List<Rule> rules, String host) {
        return rules.stream().anyMatch(rule -> "allowdomain".equals(rule.kind) && hostMatches(host, rule.value));
    }

    private static boolean allowedAccount(List<Rule> rules, String account) {
        return rules.stream().anyMatch(rule -> "allowaccount".equals(rule.kind) && account.equals(rule.value));
    }

    private static List<String> accounts(String text) {
        List<String> accounts = new ArrayList<>();
        Matcher account = ACCOUNT.matcher(text);
        while (account.find()) accounts.add(account.group());
        Matcher urls = HTTP_URL.matcher(text);
        while (urls.find()) {
            String mention = linkedAccount(urls.group());
            if (mention != null) accounts.add(mention);
        }
        return accounts;
    }

    static String firstMatch(List<Rule> rules, String text, List<String> domains) {
        return firstMatch(rules, text, domains, accounts(text));
    }

    private static String firstMatch(List<Rule> rules, String text, List<String> domains, List<String> accounts) {
        for (Rule rule : rules) {
            boolean hit = "phrase".equals(rule.kind) && top.rezeguard.utils.TextNormalizer.containsPhrase(text, rule.value);
            if ("domain".equals(rule.kind)) {
                hit = domains.stream().anyMatch(domain -> hostMatches(domain, rule.value) && !allowedHost(rules, domain));
            } else if ("account".equals(rule.kind)) {
                hit = accounts.contains(rule.value) && !allowedAccount(rules, rule.value);
            }
            if (hit) return "规则 #" + rule.id + " · " + rule.kind;
        }
        return null;
    }

    static List<String> domains(String text) {
        List<String> matches = new ArrayList<>();
        Matcher urls = HTTP_URL.matcher(text);
        while (urls.find()) {
            String host = linkHost(urls.group());
            if (host != null) matches.add(host);
        }
        Matcher matcher = DOMAIN.matcher(urls.replaceAll(" "));
        while (matcher.find()) {
            String host = canonicalHost(matcher.group(1));
            if (host != null) matches.add(host);
        }
        return matches;
    }

    private static boolean hostMatches(String host, String rule) {
        return host.equals(rule) || host.endsWith("." + rule);
    }

    private static String linkHost(String link) {
        if (link == null) return null;
        try {
            java.net.URI url = java.net.URI.create(link);
            if (!"http".equalsIgnoreCase(url.getScheme()) && !"https".equalsIgnoreCase(url.getScheme())) return null;
            if (url.getHost() != null) return canonicalHost(url.getHost());
            String authority = url.getRawAuthority();
            if (authority == null) return null;
            String host = authority.substring(authority.lastIndexOf('@') + 1).replaceFirst(":[0-9]+$", "");
            return host.contains(".") ? canonicalHost(host) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String linkedAccount(String link) {
        String host = linkHost(link);
        if (!"t.me".equals(host) && !"telegram.me".equals(host)) return null;
        String path = java.net.URI.create(link).getPath();
        if (path == null || path.length() < 2 || path.indexOf('/', 1) != -1) return null;
        String account = "@" + path.substring(1).toLowerCase(Locale.ROOT);
        return ACCOUNT.matcher(account).matches() ? account : null;
    }

    private static String canonicalHost(String value) {
        try {
            String host = IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
            return host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String normalize(String value) {
        return top.rezeguard.utils.TextNormalizer.normalize(value);
    }

    static String validate(String kind, String raw) {
        String value = normalize(raw);
        if (value.length() < 2 || value.length() > 100) throw new IllegalArgumentException("规则内容应为 2–100 个字符。");
        switch (kind) {
            case "phrase": return value;
            case "domain":
            case "allowdomain":
                String host = canonicalHost(value);
                if (host != null && host.contains(".")) return host;
                throw new IllegalArgumentException("填写单个域名，例如 example.com。");
            case "account":
            case "allowaccount":
                if (ACCOUNT.matcher(value).matches()) return value;
                throw new IllegalArgumentException("填写单个 Telegram 账号，例如 @example。");
            default: throw new IllegalArgumentException("可用类型：phrase、domain、account、allowdomain、allowaccount。");
        }
    }

    private boolean seenAcrossMembers(String group, long user, String body) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8));
            String key = "reze:duplicate:" + group + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            Long count = redis.execute(DUPLICATE_TRACKER, Collections.singletonList(key), Long.toString(user));
            return count != null && count >= 3;
        } catch (RuntimeException | NoSuchAlgorithmException e) {
            log.debug("重复引流检测暂不可用：group={}", group);
            return false;
        }
    }

    public static class Policy {
        public final boolean observe;
        public final boolean duplicates;

        Policy(boolean observe, boolean duplicates) {
            this.observe = observe;
            this.duplicates = duplicates;
        }
    }

    public static class Rule {
        public final long id;
        public final String kind;
        public final String value;

        Rule(long id, String kind, String value) {
            this.id = id;
            this.kind = kind;
            this.value = value;
        }
    }
}
