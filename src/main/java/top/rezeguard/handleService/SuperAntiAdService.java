package top.rezeguard.handleService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.MessageEntity;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.BotRecord;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.BotRecordService;
import top.rezeguard.utils.CheckUser;
import top.rezeguard.utils.ManagementMenu;
import top.rezeguard.utils.TextNormalizer;
import top.rezeguard.utils.TimerDelete;
import top.rezeguard.utils.groupCaptch.RestrictOrUnrestrictUser;

import java.util.List;
import java.util.Locale;

/**
 * Low-memory, rule-and-structure based super anti-ad engine integrated with
 * trusted whitelist, warning ladder, mute action, auditlog, and multi-group shared blacklist.
 */
@Slf4j
@Service
public class SuperAntiAdService {
    @Autowired private ManagedSanctions managedSanctions;
    private static final int CUSTOM_EMOJI_SPAM_THRESHOLD = 5;
    private static final long MUTE_SECONDS = 3600L;
    private static final long REPEAT_WINDOW_MILLIS = 90_000L;
    private static final long NEW_ACCOUNT_WINDOW_MILLIS = 10 * 60_000L;
    private static final long SHARED_SIGNATURE_CACHE_NS = java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
    private static final List<String> DEFAULT_SHARED_PHRASES = List.of(
            "带你赚u", "进我主页", "看我主页", "点我主页", "主页有惊喜", "主页联系方式",
            "日赚", "兼职日结", "刷单", "跑分", "代收代付", "搬砖套利", "带单回血",
            "查档", "社工库", "同城上门", "裸聊", "网赌", "菠菜", "棋牌上下分",
            "出u收u", "收u出u", "高价收号", "代实名"
    );
    private static final List<String> INTENT_REDIRECT = List.of(
            "主页", "简介", "私聊", "私信", "联系我", "加我", "找我", "点头像", "看头像"
    );
    private static final List<String> INTENT_PROFIT = List.of(
            "赚", "收款", "返现", "日结", "兼职", "带单", "领u", "usdt", "100+", "200+", "500+", "免费领", "暴富", "回血"
    );

    private final java.util.concurrent.ConcurrentHashMap<String, LastMessage> recentByUser =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> seenNormalUsers =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Object sharedLock = new Object();
    private List<SharedSignature> sharedSnapshot;
    private long sharedLoadedAt;

    @Value("${REZE_SHARED_AD_EDITORS:}")
    private String sharedEditors = "";

    private final JdbcTemplate db;
    private final AuditLogService audit;
    private final BotRecordService botRecordService;
    private final CheckUser checkUser;
    private final TimerDelete timerDelete;
    private final RestrictOrUnrestrictUser restrictUser;
    private final GroupGuardPolicyService guardPolicy;
    private final AdminModerationCommands adminCommands;
    @Autowired private ModerationDryRun dryRun;

    public SuperAntiAdService(JdbcTemplate db, AuditLogService audit, BotRecordService botRecordService,
                              CheckUser checkUser, TimerDelete timerDelete, RestrictOrUnrestrictUser restrictUser,
                              GroupGuardPolicyService guardPolicy, AdminModerationCommands adminCommands) {
        this.db = db;
        this.audit = audit;
        this.botRecordService = botRecordService;
        this.checkUser = checkUser;
        this.timerDelete = timerDelete;
        this.restrictUser = restrictUser;
        this.guardPolicy = guardPolicy;
        this.adminCommands = adminCommands;
    }

    public void initialize() {
        db.execute("CREATE TABLE IF NOT EXISTS group_antiad_policy ("
                + "group_id BIGINT PRIMARY KEY, "
                + "enabled BOOLEAN NOT NULL DEFAULT FALSE, "
                + "block_hidden_links BOOLEAN NOT NULL DEFAULT TRUE, "
                + "block_custom_emoji BOOLEAN NOT NULL DEFAULT TRUE, "
                + "block_inline_bot_ads BOOLEAN NOT NULL DEFAULT TRUE, "
                + "block_external_story BOOLEAN NOT NULL DEFAULT TRUE, "
                + "block_profile_ads BOOLEAN NOT NULL DEFAULT TRUE, "
                + "use_shared_blacklist BOOLEAN NOT NULL DEFAULT TRUE, "
                + "punish_action VARCHAR(16) NOT NULL DEFAULT 'delete'"
                + ") ENGINE=InnoDB");
        db.execute("CREATE TABLE IF NOT EXISTS shared_ad_signatures ("
                + "id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "kind VARCHAR(16) NOT NULL, "
                + "value VARCHAR(160) NOT NULL, "
                + "level INT NOT NULL DEFAULT 1, "
                + "added_by BIGINT NOT NULL, "
                + "created_at BIGINT NOT NULL, "
                + "UNIQUE KEY uniq_shared_ad_sig(kind, value)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin");
        seedDefaultSignatures();
    }

    private void seedDefaultSignatures() {
        long now = System.currentTimeMillis() / 1000L;
        for (String phrase : DEFAULT_SHARED_PHRASES) {
            String normalized = TextNormalizer.normalize(phrase);
            if (!normalized.isEmpty()) {
                db.update("INSERT IGNORE INTO shared_ad_signatures(kind, value, level, added_by, created_at) VALUES('phrase',?,1,0,?)",
                        normalized, now);
            }
        }
    }

    public AntiAdPolicy getPolicy(String groupId) {
        List<AntiAdPolicy> rows = db.query(
                "SELECT enabled, block_hidden_links, block_custom_emoji, block_inline_bot_ads, "
                        + "block_external_story, block_profile_ads, use_shared_blacklist, punish_action "
                        + "FROM group_antiad_policy WHERE group_id=?",
                (rs, row) -> new AntiAdPolicy(
                        rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3), rs.getBoolean(4),
                        rs.getBoolean(5), rs.getBoolean(6), rs.getBoolean(7), rs.getString(8)),
                Long.parseLong(groupId));
        return rows.isEmpty() ? AntiAdPolicy.defaults() : rows.get(0);
    }

    public void savePolicy(String groupId, long actor, AntiAdPolicy p) {
        String action = List.of("delete", "warn", "mute").contains(p.punishAction) ? p.punishAction : "delete";
        db.update("INSERT INTO group_antiad_policy(group_id, enabled, block_hidden_links, block_custom_emoji, "
                        + "block_inline_bot_ads, block_external_story, block_profile_ads, use_shared_blacklist, punish_action) "
                        + "VALUES(?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE "
                        + "enabled=?, block_hidden_links=?, block_custom_emoji=?, block_inline_bot_ads=?, "
                        + "block_external_story=?, block_profile_ads=?, use_shared_blacklist=?, punish_action=?",
                Long.parseLong(groupId), p.enabled, p.blockHiddenLinks, p.blockCustomEmoji, p.blockInlineBotAds,
                p.blockExternalAndStory, p.blockProfileAds, p.useSharedBlacklist, action,
                p.enabled, p.blockHiddenLinks, p.blockCustomEmoji, p.blockInlineBotAds,
                p.blockExternalAndStory, p.blockProfileAds, p.useSharedBlacklist, action);
        audit.record(groupId, Long.toString(actor), "ANTIAD_SETTINGS",
                "enabled=" + p.enabled + ",action=" + action, null, null);
    }

    public AntiAdPolicy toggleOption(String groupId, long actor, String key) {
        AntiAdPolicy c = getPolicy(groupId);
        AntiAdPolicy updated;
        switch (key) {
            case "enabled":
                updated = new AntiAdPolicy(!c.enabled, c.blockHiddenLinks, c.blockCustomEmoji, c.blockInlineBotAds,
                        c.blockExternalAndStory, c.blockProfileAds, c.useSharedBlacklist, c.punishAction);
                break;
            case "links":
                updated = new AntiAdPolicy(c.enabled, !c.blockHiddenLinks, c.blockCustomEmoji, c.blockInlineBotAds,
                        c.blockExternalAndStory, c.blockProfileAds, c.useSharedBlacklist, c.punishAction);
                break;
            case "emoji":
                updated = new AntiAdPolicy(c.enabled, c.blockHiddenLinks, !c.blockCustomEmoji, c.blockInlineBotAds,
                        c.blockExternalAndStory, c.blockProfileAds, c.useSharedBlacklist, c.punishAction);
                break;
            case "inline":
                updated = new AntiAdPolicy(c.enabled, c.blockHiddenLinks, c.blockCustomEmoji, !c.blockInlineBotAds,
                        c.blockExternalAndStory, c.blockProfileAds, c.useSharedBlacklist, c.punishAction);
                break;
            case "external":
                updated = new AntiAdPolicy(c.enabled, c.blockHiddenLinks, c.blockCustomEmoji, c.blockInlineBotAds,
                        !c.blockExternalAndStory, c.blockProfileAds, c.useSharedBlacklist, c.punishAction);
                break;
            case "profile":
                updated = new AntiAdPolicy(c.enabled, c.blockHiddenLinks, c.blockCustomEmoji, c.blockInlineBotAds,
                        c.blockExternalAndStory, !c.blockProfileAds, c.useSharedBlacklist, c.punishAction);
                break;
            case "shared":
                updated = new AntiAdPolicy(c.enabled, c.blockHiddenLinks, c.blockCustomEmoji, c.blockInlineBotAds,
                        c.blockExternalAndStory, c.blockProfileAds, !c.useSharedBlacklist, c.punishAction);
                break;
            case "action":
                String next = "delete".equals(c.punishAction) ? "warn"
                        : "warn".equals(c.punishAction) ? "mute" : "delete";
                updated = new AntiAdPolicy(c.enabled, c.blockHiddenLinks, c.blockCustomEmoji, c.blockInlineBotAds,
                        c.blockExternalAndStory, c.blockProfileAds, c.useSharedBlacklist, next);
                break;
            default:
                return c;
        }
        savePolicy(groupId, actor, updated);
        return updated;
    }

    public boolean addSharedSignature(String kindRaw, String rawValue, int level, long actor) {
        requireSharedEditor(actor);
        String kind = kindRaw == null ? "" : kindRaw.trim().toLowerCase(Locale.ROOT);
        if (!List.of("phrase", "domain", "account", "profile").contains(kind)) {
            throw new IllegalArgumentException("可用特征类型：phrase、domain、account、profile。");
        }
        String value = TextNormalizer.normalize(rawValue);
        if (value.length() < 2 || value.length() > 100) {
            throw new IllegalArgumentException("特征内容长度需为 2–100 个字符。");
        }
        int safeLevel = (level >= 2) ? 2 : 1;
        synchronized (sharedLock) {
            int rows = db.update("INSERT IGNORE INTO shared_ad_signatures(kind, value, level, added_by, created_at) VALUES(?,?,?,?,?)",
                    kind, value, safeLevel, actor, System.currentTimeMillis() / 1000L);
            sharedSnapshot = null;
            return rows > 0;
        }
    }

    public boolean removeSharedSignature(long id, long actor) {
        requireSharedEditor(actor);
        synchronized (sharedLock) {
            int rows = db.update("DELETE FROM shared_ad_signatures WHERE id=?", id);
            sharedSnapshot = null;
            return rows > 0;
        }
    }

    private void requireSharedEditor(long actor) {
        String id = Long.toString(actor);
        for (String editor : sharedEditors.split(",")) {
            if (id.equals(editor.trim())) return;
        }
        throw new IllegalArgumentException("只有部署方指定的共享规则维护者可以修改共享库。");
    }

    public List<SharedSignature> listSharedSignatures() {
        return db.query("SELECT id, kind, value, level FROM shared_ad_signatures ORDER BY id DESC LIMIT 50",
                (rs, row) -> new SharedSignature(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4)));
    }

    private List<SharedSignature> matchingSignatures() {
        synchronized (sharedLock) {
            long now = System.nanoTime();
            if (sharedSnapshot == null || now - sharedLoadedAt >= SHARED_SIGNATURE_CACHE_NS) {
                sharedSnapshot = db.query("SELECT id, kind, value, level FROM shared_ad_signatures ORDER BY level DESC, id DESC",
                        (rs, row) -> new SharedSignature(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4)));
                sharedLoadedAt = now;
            }
            return sharedSnapshot;
        }
    }

    /**
     * Checks structured ad signals, profile signals, and shared blacklist.
     * Returns true if message was intercepted and deleted.
     */
    public boolean checkAndEnforce(AbsSender sender, Update update) throws TelegramApiException {
        Message msg = update.getMessage();
        if (msg == null) return false;
        String groupId = msg.getChatId().toString();
        AntiAdPolicy policy = getPolicy(groupId);
        if (!policy.enabled) return false;

        User from = msg.getFrom();
        boolean isChannelMask = msg.getSenderChat() != null && !msg.getChatId().equals(msg.getSenderChat().getId());
        if (!isChannelMask && from != null) {
            if (checkUser.isGroupAdmin(sender, update)) return false;
            if (guardPolicy != null && guardPolicy.isTrusted(groupId, from.getId())) return false;
        }

        Hit hit = inspectMessage(msg, policy, groupId, from, isChannelMask, !update.hasEditedMessage());
        if (hit == null) {
            if (!update.hasEditedMessage() && !isChannelMask && from != null) {
                markNormalSpeech(groupId, from.getId());
            }
            return false;
        }

        long userId = from == null || msg.getSenderChat() != null ? 0L : from.getId();
        String effectiveAction = hit.highSeverity ? "mute" : policy.punishAction;
        if (dryRun != null && dryRun.enabled(groupId)) {
            String action = userId > 0 ? punishActionLabel(effectiveAction) : "删除消息";
            if (userId > 0 && "warn".equals(effectiveAction) && adminCommands != null) {
                action = "删除消息并" + adminCommands.previewAutomatedWarning(groupId, userId);
            }
            Long target = isChannelMask ? msg.getSenderChat().getId() : from == null ? null : from.getId();
            dryRun.record(groupId, target, msg.getMessageId(), "超强去广告 · " + hit.reason, action);
            return true;
        }

        try {
            if (!Boolean.TRUE.equals(sender.execute(new DeleteMessage(groupId, msg.getMessageId())))) return false;
        } catch (TelegramApiException e) {
            log.warn("Anti-ad delete failed: groupId={}, messageId={}", groupId, msg.getMessageId(), e);
            return false;
        }

        String actionNote = "已删除消息";

        if (userId > 0 && "mute".equals(effectiveAction) && muteForAd(sender, msg, groupId, userId, hit.reason)) {
            actionNote = "已删除消息并禁言 1 小时";
        } else if (userId > 0 && "warn".equals(effectiveAction) && adminCommands != null) {
            String warnSummary = adminCommands.recordAutomatedWarning(sender, groupId, userId, hit.reason, msg.getMessageId());
            actionNote = "已删除消息并" + warnSummary;
            audit.record(groupId, Long.toString(userId), "ANTIAD_WARN", hit.reason + " | " + warnSummary, null, msg.getMessageId());
        } else {
            audit.record(groupId, msg.getSenderChat() != null ? msg.getSenderChat().getId().toString() : Long.toString(userId), "ANTIAD_DELETE", hit.reason, null, msg.getMessageId());
        }

        String displayName = isChannelMask
                ? ManagementMenu.escape(msg.getSenderChat().getTitle())
                : ManagementMenu.escape(from == null ? "成员" : from.getFirstName());
        String mention = userId > 0
                ? "<a href=\"tg://user?id=" + userId + "\">" + displayName + "</a>"
                : "<b>" + displayName + "</b>";
        SendMessage notice = SendMessage.builder()
                .chatId(groupId)
                .parseMode("HTML")
                .text("🛡️ 拦截疑似广告（" + mention + "）：" + ManagementMenu.escape(hit.reason) + "，" + actionNote + "。")
                .build();
        if (Boolean.TRUE.equals(msg.getIsTopicMessage())) {
            notice.setMessageThreadId(msg.getMessageThreadId());
        }
        timerDelete.sendTimedMessage(sender, notice, 12);
        return true;
    }

    private boolean muteForAd(AbsSender sender, Message message, String group, long user, String reason) {
        try {
            if (managedSanctions != null) {
                int until = Math.toIntExact(java.time.Instant.now().getEpochSecond() + MUTE_SECONDS);
                return managedSanctions.apply(sender, group, user, true, until, "ANTIAD_MUTE", reason, message.getMessageId());
            }
            if (restrictUser.restrictUser(sender, user, group, MUTE_SECONDS)) {
                audit.record(group, Long.toString(user), "ANTIAD_MUTE", reason, null, message.getMessageId());
                return true;
            }
        } catch (TelegramApiException e) {
            log.warn("广告禁言未获确认：group={}, user={}", group, user, e);
        }
        return false;
    }

    Hit inspectMessage(Message msg, AntiAdPolicy policy, String groupId, User from, boolean isChannelMask) {
        return inspectMessage(msg, policy, groupId, from, isChannelMask, true);
    }

    private Hit inspectMessage(Message msg, AntiAdPolicy policy, String groupId, User from,
                               boolean isChannelMask, boolean countRepeat) {
        String text = msg.hasText() ? msg.getText() : (msg.getCaption() == null ? "" : msg.getCaption());
        List<MessageEntity> entities = msg.hasText() ? msg.getEntities() : msg.getCaptionEntities();

        // 1. Hidden entities: text_link
        if (policy.blockHiddenLinks && entities != null) {
            for (MessageEntity entity : entities) {
                if ("text_link".equals(entity.getType()) && StringUtils.hasText(entity.getUrl())) {
                    return new Hit("包含隐藏超链接", false);
                }
            }
        }

        // 2. Inline bot ads (via_bot) & inline keyboard with URL buttons
        if (policy.blockInlineBotAds) {
            if (msg.getViaBot() != null) {
                return new Hit("通过内联机器人发送广告消息", false);
            }
            if (hasUrlKeyboard(msg.getReplyMarkup())) {
                return new Hit("包含带链接的内联广告按钮", true);
            }
        }

        // 3. External reply & story forwarding
        if (policy.blockExternalAndStory) {
            if (msg.getExternalReplyInfo() != null && msg.getExternalReplyInfo().getChat() != null
                    && !msg.getChatId().equals(msg.getExternalReplyInfo().getChat().getId())) {
                return new Hit("包含外部群组/频道引用", false);
            }
            if (msg.getStory() != null) {
                return new Hit("转发外部动态（Story）", false);
            }
        }

        // 4. Custom emoji spam (dense custom_emoji obfuscation)
        if (policy.blockCustomEmoji && entities != null) {
            long customEmojiCount = entities.stream().filter(e -> "custom_emoji".equals(e.getType())).count();
            if (customEmojiCount >= CUSTOM_EMOJI_SPAM_THRESHOLD) {
                return new Hit("密集自定义表情拼字广告", false);
            }
        }

        // 5. Account profile checks
        if (policy.blockProfileAds) {
            if (!isChannelMask && from != null && isFirstMessageAd(groupId, from.getId(), msg)) {
                return new Hit("新账号首条消息即发送链接/转发广告", false);
            }
        }

        // 6. Multi-group shared ad signature blacklist (message body + user profile name/username)
        if (policy.useSharedBlacklist) {
            List<SharedSignature> signatures = matchingSignatures();
            if (!signatures.isEmpty()) {
                String profileText = buildProfileText(from);
                for (SharedSignature sig : signatures) {
                    boolean matched = false;
                    if ("profile".equals(sig.kind) && policy.blockProfileAds && !profileText.isEmpty()) {
                        matched = TextNormalizer.containsPhrase(profileText, sig.value);
                    } else if (("phrase".equals(sig.kind) || "domain".equals(sig.kind) || "account".equals(sig.kind))
                            && !text.isEmpty()) {
                        matched = TextNormalizer.containsPhrase(text, sig.value);
                    }
                    if (matched) {
                        return new Hit("命中共享广告特征库 #" + sig.id + "（" + sig.kind + "）", sig.level >= 2);
                    }
                }
            }
        }

        // 7. Zero-link pure-text solicitation intent (redirect + profit/payment bait)
        if (!text.isEmpty() && matchesSolicitationIntent(text)) {
            return new Hit("疑似无链接引流广告（诱导跳转+收益/收款话术）", false);
        }

        // 8. Same-user repeated identical message within 90s
        if (countRepeat && !isChannelMask && from != null && !text.isEmpty() && isSameUserRepeatSpam(groupId, from.getId(), text)) {
            return new Hit("短时间重复刷屏广告", false);
        }

        return null;
    }

    String bioAdSignature(String bio) {
        String normalized = TextNormalizer.normalize(bio);
        if (normalized.isEmpty()) return null;
        for (SharedSignature signature : matchingSignatures()) {
            if (TextNormalizer.containsPhrase(normalized, signature.value)) return "共享广告特征 #" + signature.id;
        }
        return matchesSolicitationIntent(normalized) ? "诱导跳转与收益话术" : null;
    }

    static boolean matchesSolicitationIntent(String text) {
        boolean hasRedirect = false;
        for (String k : INTENT_REDIRECT) {
            if (TextNormalizer.containsPhrase(text, k)) {
                hasRedirect = true;
                break;
            }
        }
        if (!hasRedirect) return false;
        for (String p : INTENT_PROFIT) {
            if (TextNormalizer.containsPhrase(text, p)) {
                return true;
            }
        }
        return false;
    }

    private boolean isSameUserRepeatSpam(String groupId, long userId, String text) {
        String compact = TextNormalizer.compact(text);
        if (compact.length() < 3) return false;
        long now = System.currentTimeMillis();
        String key = groupId + ":" + userId;
        LastMessage prev = recentByUser.put(key, new LastMessage(compact, now));
        return prev != null && compact.equals(prev.compactText) && (now - prev.timestampMillis) <= REPEAT_WINDOW_MILLIS;
    }

    private void markNormalSpeech(String groupId, long userId) {
        String key = groupId + ":" + userId;
        if (!seenNormalUsers.add(key)) return;
        try {
            BotRecord record = botRecordService.selBotRecordByGidAndUid(groupId, Long.toString(userId));
            if (record != null && (record.getNormalcount() == null || record.getNormalcount() <= 0)) {
                BotRecord patch = new BotRecord();
                patch.setNormalcount(1);
                botRecordService.updateRecordByGidAndUid(groupId, Long.toString(userId), patch);
            }
        } catch (Exception ignored) {
            // Non-critical normal-speech bookkeeping.
        }
    }

    private boolean isFirstMessageAd(String groupId, long userId, Message msg) {
        if (!GroupGuardPolicyService.containsLink(msg) && !GroupGuardPolicyService.isForwarded(msg)
                && !hasUrlKeyboard(msg.getReplyMarkup())) {
            return false;
        }
        if (seenNormalUsers.contains(groupId + ":" + userId)) {
            return false;
        }
        BotRecord record = botRecordService.selBotRecordByGidAndUid(groupId, Long.toString(userId));
        if (record == null || !StringUtils.hasText(record.getJointimestamp())) {
            // Existing members without a recent join record must not be misclassified as brand-new accounts.
            return false;
        }
        int normalCount = record.getNormalcount() == null ? 0 : record.getNormalcount();
        if (normalCount > 0) {
            return false;
        }
        try {
            long rawTs = Long.parseLong(record.getJointimestamp().trim());
            long joinMillis = rawTs < 100_000_000_000L ? rawTs * 1000L : rawTs;
            long elapsed = System.currentTimeMillis() - joinMillis;
            return elapsed >= 0 && elapsed <= NEW_ACCOUNT_WINDOW_MILLIS;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static boolean hasUrlKeyboard(InlineKeyboardMarkup markup) {
        if (markup == null || markup.getKeyboard() == null) return false;
        for (List<InlineKeyboardButton> row : markup.getKeyboard()) {
            if (row == null) continue;
            for (InlineKeyboardButton btn : row) {
                if (btn != null && StringUtils.hasText(btn.getUrl())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String buildProfileText(User from) {
        if (from == null) return "";
        StringBuilder sb = new StringBuilder();
        if (StringUtils.hasText(from.getFirstName())) sb.append(from.getFirstName()).append(' ');
        if (StringUtils.hasText(from.getLastName())) sb.append(from.getLastName()).append(' ');
        if (StringUtils.hasText(from.getUserName())) sb.append('@').append(from.getUserName());
        return sb.toString().trim();
    }

    public static String punishActionLabel(String action) {
        if ("warn".equals(action)) return "删除并记警告";
        if ("mute".equals(action)) return "删除并禁言 1 小时";
        return "仅删除消息";
    }

    public static class AntiAdPolicy {
        public final boolean enabled;
        public final boolean blockHiddenLinks;
        public final boolean blockCustomEmoji;
        public final boolean blockInlineBotAds;
        public final boolean blockExternalAndStory;
        public final boolean blockProfileAds;
        public final boolean useSharedBlacklist;
        public final String punishAction;

        public AntiAdPolicy(boolean enabled, boolean blockHiddenLinks, boolean blockCustomEmoji,
                            boolean blockInlineBotAds, boolean blockExternalAndStory, boolean blockProfileAds,
                            boolean useSharedBlacklist, String punishAction) {
            this.enabled = enabled;
            this.blockHiddenLinks = blockHiddenLinks;
            this.blockCustomEmoji = blockCustomEmoji;
            this.blockInlineBotAds = blockInlineBotAds;
            this.blockExternalAndStory = blockExternalAndStory;
            this.blockProfileAds = blockProfileAds;
            this.useSharedBlacklist = useSharedBlacklist;
            this.punishAction = punishAction;
        }

        public static AntiAdPolicy defaults() {
            return new AntiAdPolicy(false, true, true, true, true, true, false, "delete");
        }
    }

    public static class SharedSignature {
        public final long id;
        public final String kind;
        public final String value;
        public final int level;

        public SharedSignature(long id, String kind, String value, int level) {
            this.id = id;
            this.kind = kind;
            this.value = value;
            this.level = level;
        }
    }

    static class Hit {
        final String reason;
        final boolean highSeverity;

        Hit(String reason, boolean highSeverity) {
            this.reason = reason;
            this.highSeverity = highSeverity;
        }
    }

    private static class LastMessage {
        final String compactText;
        final long timestampMillis;

        LastMessage(String compactText, long timestampMillis) {
            this.compactText = compactText;
            this.timestampMillis = timestampMillis;
        }
    }
}
