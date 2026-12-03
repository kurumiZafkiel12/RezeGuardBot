package top.rezeguard.handleService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.methods.CopyMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.bots.AbsSender;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import top.rezeguard.entity.AuditLog;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.utils.SendContent;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class ModerationConsole {
    private final AntiRaidService raid;
    private final ReportInbox reports;
    private final ModerationRules rules;
    @Autowired
    private top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap sessions = new top.rezeguard.utils.ruleCacheMap.AddRuleCacheMap();
    @Autowired(required = false)
    private GroupGuardPolicyService guardPolicy;
    @Autowired(required = false)
    private AdminModerationCommands adminCommands;
    @Autowired(required = false)
    private GroupConfigTransferService configTransfer;
    @Autowired(required = false)
    private SuperAntiAdService superAntiAd;
    @Autowired
    private JoinRequestMenu joinRequestMenu;
    @Autowired private ModerationDryRun dryRun;
    @Autowired private PunishmentReviewMenu punishmentReviewMenu;
    @Autowired private GroupControlStore groupControls;
    @Autowired private top.rezeguard.sqlService.AuditLogService auditLogs;
    private final SendContent content;

    public ModerationConsole(AntiRaidService raid, ReportInbox reports, ModerationRules rules, SendContent content) {
        this.raid = raid;
        this.reports = reports;
        this.rules = rules;
        this.content = content;
    }

    public String open(AbsSender sender, Update update, String group, long actor, String callback) throws TelegramApiException {
        String[] parts = callback.split(":", -1);
        if (parts.length < 2 || parts.length > 3) return "入口无效。";
        long groupId = Long.parseLong(group);
        String action = parts[1];
        String footer = "";
        long id = 0;
        String param = parts.length == 3 ? parts[2] : "";
        if (parts.length == 3 && !"lock".equals(action) && !"ad".equals(action)) {
            try {
                id = Long.parseLong(parts[2]);
                if (id <= 0) return "入口无效。";
            } catch (NumberFormatException ignored) {
                return "入口无效。";
            }
        }
        switch (action) {
            case "desk":
                render(sender, update, "群管工作台\n选择要处理的事项。\n提示：私聊可直接发送 /exportcfg 导出配置，/copycfg 源群ID 复制配置，或 /adadd /adlist 维护共享去广告库。", List.of(
                        "🚨 Anti-Raid##mod:raid%%📮 举报待办##mod:pending",
                        "📝 文字规则与观察##mod:rules%%🔒 内容锁与新人保护##mod:locks",
                        "🛡️ 超强去广告##mod:antiad%%⚠️ 警告规则设置##mod:warns",
                        "🚪 入群审批##mod:joinQueue%%🧪 群管试运行##mod:dryRun",
                        "⚖️ 处罚复核##mod:review%%📎 附件防护##mod:files",
                        "◀️ 返回防护概览##protectionOverview"));
                return null;
            case "filesDelete":
            case "filesBan":
            case "filesOff":
                String fileMode = "filesDelete".equals(action) ? "delete" : "filesBan".equals(action) ? "ban" : "off";
                groupControls.setFiles(group, fileMode);
                auditLogs.record(group, Long.toString(actor), "UNSAFE_FILE_SETTINGS", "高危附件策略 " + fileMode, null, null);
                // Show the saved policy with the same controls.
            case "files":
                String mode = groupControls.get(group).fileMode;
                render(sender, update, "高危附件防护\n当前策略：" + ("delete".equals(mode) ? "仅删除"
                        : "ban".equals(mode) ? "删除并封禁" : "已关闭")
                        + "\n检测文件名中的可执行后缀，例如 .apk、.exe、.bat 和 .scr。管理员和信任名单成员豁免。",
                        List.of("🗑️ 仅删除##mod:filesDelete%%🚫 删除并封禁##mod:filesBan",
                                "🔴 关闭##mod:filesOff%%◀️ 返回工作台##mod:desk"));
                return null;
            case "review":
                punishmentReviewMenu.open(sender, actor, group);
                return null;
            case "dryRun":
                dryRunSettings(sender, update, group);
                return null;
            case "dryRunInspect":
                render(sender, update, "关闭试运行？\n关闭后，下次命中规则将恢复正式处置。",
                        List.of("确认关闭##mod:dryRunOff", "返回##mod:dryRun"));
                return null;
            case "dryRunOn":
            case "dryRunOff":
                dryRun.setEnabled(group, actor, "dryRunOn".equals(action));
                dryRunSettings(sender, update, group);
                return null;
            case "joinQueue":
                joinRequestMenu.open(sender, actor, groupId);
                return null;
            case "ad":
                if (superAntiAd == null) return "超强去广告服务未就绪。";
                superAntiAd.toggleOption(group, actor, param);
                antiAdSettings(sender, update, group);
                return null;
            case "antiad":
                if (superAntiAd == null) return "超强去广告服务未就绪。";
                antiAdSettings(sender, update, group);
                return null;
            case "lock":
                if (guardPolicy == null) return "内容锁服务未就绪。";
                guardPolicy.toggleLock(group, actor, param);
                lockSettings(sender, update, group);
                return null;
            case "locks":
                if (guardPolicy == null) return "内容锁服务未就绪。";
                lockSettings(sender, update, group);
                return null;
            case "warnLimit":
                if (adminCommands == null) return "警告设置服务未就绪。";
                adminCommands.cycleWarnLimit(group, actor);
                warnSettings(sender, update, group);
                return null;
            case "warnAction":
                if (adminCommands == null) return "警告设置服务未就绪。";
                adminCommands.cycleWarnAction(group, actor);
                warnSettings(sender, update, group);
                return null;
            case "warns":
                if (adminCommands == null) return "警告设置服务未就绪。";
                warnSettings(sender, update, group);
                return null;
            case "raidConfirm":
                if (id == 0) return "本轮保护已结束。";
                render(sender, update, "结束这轮 Anti-Raid？\n新的入群事件将恢复正常流程，系统会尝试清理这轮的临时限制。",
                        List.of("确认结束##mod:raidStop:" + id, "返回##mod:raid"));
                return null;
            case "raidStop":
                footer = raid.stop(groupId, actor, id) ? "已结束本轮保护，临时限制将自动恢复。" : "此轮保护已结束或已更换。";
                // Fall through to the current incident.
            case "raid":
                List<String> raidButtons = new ArrayList<>();
                long end = raid.currentEnd(groupId);
                if (end > 0) raidButtons.add("结束本轮##mod:raidConfirm:" + end);
                raidButtons.add("入群审批##mod:joinQueue");
                raidButtons.add("返回工作台##mod:desk");
                render(sender, update, "Anti-Raid\n" + raid.status(groupId)
                        + "\n当前追踪的临时限制：" + raid.tracked(groupId) + suffix(footer), raidButtons);
                return null;
            case "pending":
            case "closed":
                reportList(sender, update, groupId, "closed".equals(action), id);
                return null;
            case "delete":
                ReportInbox.Report report = reports.find(groupId, id);
                if (report == null) return "找不到该举报。";
                render(sender, update, "确认删除举报 #" + id + " 的原消息？\n目标消息 ID：" + report.message,
                        List.of("确认删除##mod:deleteYes:" + id, "返回##mod:case:" + id));
                return null;
            case "deleteYes":
            case "dismiss":
                footer = reports.decide(sender, groupId, id, actor, "deleteYes".equals(action));
                reportDetails(sender, update, groupId, id, footer);
                return null;
            case "evidence":
                ReportInbox.Report entry = reports.find(groupId, id);
                if (entry == null) return "找不到该举报。";
                try {
                    sender.execute(CopyMessage.builder().chatId(Long.toString(actor)).fromChatId(group)
                            .messageId(entry.message).build());
                    return "原消息已发到当前私聊。";
                } catch (TelegramApiException e) {
                    return "原消息已不可用，或 Telegram 禁止复制。";
                }
            case "case":
                reportDetails(sender, update, groupId, id, "");
                return null;
            case "observe":
            case "enforce":
                rules.setMode(group, actor, "observe".equals(action));
                ruleSettings(sender, update, group);
                return null;
            case "dupOn":
            case "dupOff":
                rules.setDuplicates(group, actor, "dupOn".equals(action));
                ruleSettings(sender, update, group);
                return null;
            case "rules":
                ruleSettings(sender, update, group);
                return null;
            case "ruleList":
                List<ModerationRules.Rule> entries = rules.list(group);
                String rows = entries.stream().map(rule -> "#" + rule.id + " " + rule.kind + " · " + rule.value)
                        .collect(Collectors.joining("\n"));
                render(sender, update, "文字规则\n" + (rows.isEmpty() ? "暂无规则。" : rows),
                        List.of("返回规则设置##mod:rules"));
                return null;
            default:
                return "入口无效。";
        }
    }

    public boolean command(AbsSender sender, Update update, String group, long user, String input)
            throws TelegramApiException {
        String[] parts = input.trim().split("\\s+", 3);
        String result;
        if ("/myreports".equalsIgnoreCase(parts[0])) {
            List<String> mine = reports.mine(user);
            result = mine.isEmpty() ? "你暂无举报记录。" : "我的举报\n" + String.join("\n", mine);
        } else if (group == null) {
            result = "请先在私聊管理菜单中打开你有权限管理的群。";
        } else {
            try {
                if ("/ruletest".equalsIgnoreCase(parts[0]) && parts.length >= 2) {
                    String sample = input.substring(input.indexOf(parts[0]) + parts[0].length()).trim();
                    String hit = rules.preview(group, sample);
                    result = hit == null ? "未命中当前群的本地文字规则。" : "样例命中 " + hit;
                } else if ("/ruleadd".equalsIgnoreCase(parts[0]) && parts.length == 3) {
                    result = rules.add(group, user, parts[1].toLowerCase(java.util.Locale.ROOT), parts[2])
                            ? "规则已保存。" : "相同规则已存在。";
                } else if ("/ruledel".equalsIgnoreCase(parts[0]) && parts.length == 2 && parts[1].matches("[0-9]{1,18}")) {
                    result = rules.remove(group, user, Long.parseLong(parts[1])) ? "规则已删除。" : "当前群中没有这条规则。";
                } else if ("/exportcfg".equalsIgnoreCase(parts[0]) && configTransfer != null) {
                    result = configTransfer.exportSummary(group);
                } else if ("/copycfg".equalsIgnoreCase(parts[0]) && parts.length == 2 && configTransfer != null) {
                    result = configTransfer.copyConfig(parts[1].trim(), group, user);
                } else if ("/adlist".equalsIgnoreCase(parts[0]) && superAntiAd != null) {
                    List<SuperAntiAdService.SharedSignature> sigs = superAntiAd.listSharedSignatures();
                    result = sigs.isEmpty() ? "共享广告特征库暂无记录。可用 /adadd 类型 内容 [1|2] 添加。"
                            : "共享广告特征库（最近 " + sigs.size() + " 条）：\n" + sigs.stream()
                            .map(s -> "#" + s.id + " [" + s.kind + "/L" + s.level + "] " + s.value)
                            .collect(Collectors.joining("\n"));
                } else if ("/adadd".equalsIgnoreCase(parts[0]) && parts.length == 3 && superAntiAd != null) {
                    String rest = parts[2].trim();
                    int level = 1;
                    if (rest.endsWith(" 2")) {
                        level = 2;
                        rest = rest.substring(0, rest.length() - 2).trim();
                    } else if (rest.endsWith(" 1")) {
                        rest = rest.substring(0, rest.length() - 2).trim();
                    }
                    result = superAntiAd.addSharedSignature(parts[1], rest, level, user)
                            ? "✅ 已加入共享广告特征库（级别 L" + level + "）。" : "相同共享特征已存在。";
                } else if ("/addel".equalsIgnoreCase(parts[0]) && parts.length == 2 && parts[1].matches("[0-9]{1,18}") && superAntiAd != null) {
                    result = superAntiAd.removeSharedSignature(Long.parseLong(parts[1]), user)
                            ? "✅ 已从共享广告特征库删除 #" + parts[1] + "。" : "未找到编号 #" + parts[1] + "。";
                } else {
                    result = "用法：/ruleadd 类型 内容、/ruledel 编号、/ruletest 文字、/exportcfg、/copycfg 源群ID、/adadd 类型 内容 [1|2]、/addel 编号、/adlist。";
                }
            } catch (IllegalArgumentException e) {
                result = e.getMessage();
            }
        }
        sender.execute(SendMessage.builder().chatId(Long.toString(user)).text(result)
                .disableWebPagePreview(true).build());
        return true;
    }

    private void reportList(AbsSender sender, Update update, long group, boolean closed, long before) throws TelegramApiException {
        List<ReportInbox.Report> entries = reports.list(group, closed, before == 0 ? Long.MAX_VALUE : before);
        List<String> buttons = new ArrayList<>();
        List<ReportInbox.Report> visible = entries.subList(0, Math.min(8, entries.size()));
        for (ReportInbox.Report report : visible) {
            buttons.add("#" + report.id + " · " + ReportInbox.label(report.state) + "##mod:case:" + report.id);
        }
        if (entries.size() > 8) {
            buttons.add("下一页##mod:" + (closed ? "closed" : "pending") + ":" + visible.get(7).id);
        }
        buttons.add("待办##mod:pending%%已处理##mod:closed");
        buttons.add("返回工作台##mod:desk");
        render(sender, update, (closed ? "已处理举报" : "举报待办") + (visible.isEmpty() ? "\n暂无记录。" : "\n请选择一条举报。"), buttons);
    }

    private void reportDetails(AbsSender sender, Update update, long group, long id, String feedback)
            throws TelegramApiException {
        ReportInbox.Report report = reports.find(group, id);
        if (report == null) {
            reportList(sender, update, group, false, 0);
            return;
        }
        List<String> reasons = reports.reasons(id).stream().filter(reason -> !reason.isBlank()).collect(Collectors.toList());
        String text = "举报 #" + id + " · " + ReportInbox.label(report.state) + "\n目标消息 ID：" + report.message
                + "\n提交人数：" + reports.count(id)
                + (report.actor == null ? "" : "\n最后处理人 ID：" + report.actor)
                + (reasons.isEmpty() ? "" : "\n举报说明（最多 5 条）\n" + String.join("\n", reasons))
                + suffix(feedback);
        List<String> buttons = new ArrayList<>();
        buttons.add("查看原消息##mod:evidence:" + id);
        if ("pending".equals(report.state)) {
            buttons.add("删除消息##mod:delete:" + id + "%%驳回##mod:dismiss:" + id);
        } else if ("deleting".equals(report.state)) {
            buttons.add("重试删除##mod:delete:" + id);
        }
        buttons.add("返回待办##mod:pending%%已处理##mod:closed");
        render(sender, update, text, buttons);
    }

    private void ruleSettings(AbsSender sender, Update update, String group) throws TelegramApiException {
        ModerationRules.Policy policy = rules.policy(group);
        render(sender, update, "文字规则与观察\n当前：" + (policy.observe ? "观察模式" : "执行模式")
                + "\n重复引流检测：" + (policy.duplicates ? "开启" : "关闭")
                + "\n\n观察模式仅记录文字规则命中（支持繁简与抗混淆）。入群验证、防刷屏和人工处置独立。"
                + "\n\n在此私聊输入 /ruleadd 类型 内容、/ruledel 编号，或 /ruletest 测试文字。"
                + "\n类型：phrase 短语、domain 拦截域名、account 拦截账号、allowdomain 域名例外、allowaccount 账号例外。",
                List.of("只观察##mod:observe%%执行删除##mod:enforce",
                        (policy.duplicates ? "关闭重复检测##mod:dupOff" : "开启重复检测##mod:dupOn"),
                        "规则列表##mod:ruleList", "返回工作台##mod:desk"));
    }

    private void lockSettings(AbsSender sender, Update update, String group) throws TelegramApiException {
        GroupGuardPolicyService.LockPolicy p = guardPolicy.getPolicy(group);
        String cooldownLabel = p.newcomerCooldownMinutes <= 0 ? "关闭" : p.newcomerCooldownMinutes + " 分钟";
        render(sender, update, "内容锁与新人保护\n禁止链接：" + (p.lockLinks ? "开启" : "关闭")
                + "\n禁止转发：" + (p.lockForwards ? "开启" : "关闭")
                + "\n禁止贴纸/GIF：" + (p.lockStickers ? "开启" : "关闭")
                + "\n禁止语音/视频笔记：" + (p.lockVoice ? "开启" : "关闭")
                + "\n新人冷启动限制：" + cooldownLabel + "（入群冷却期内禁链/禁转/禁媒体）"
                + "\n\n管理员与 /trust 信任白名单成员不受限制。",
                List.of(
                        (p.lockLinks ? "关闭禁链接" : "开启禁链接") + "##mod:lock:links%%"
                                + (p.lockForwards ? "关闭禁转发" : "开启禁转发") + "##mod:lock:forwards",
                        (p.lockStickers ? "关闭禁贴纸" : "开启禁贴纸") + "##mod:lock:stickers%%"
                                + (p.lockVoice ? "关闭禁语音" : "开启禁语音") + "##mod:lock:voice",
                        "切换新人冷却（当前：" + cooldownLabel + "）##mod:lock:cooldown",
                        "返回工作台##mod:desk"));
    }

    private void warnSettings(AbsSender sender, Update update, String group) throws TelegramApiException {
        AdminModerationCommands.WarnSettings s = adminCommands.getWarnSettings(group);
        render(sender, update, "警告规则设置\n警告上限：" + s.warnLimit + " 次"
                + "\n达上限动作：" + AdminModerationCommands.actionLabel(s.warnAction)
                + "\n警告有效期：" + s.expireDays + " 天"
                + "\n\n群内管理员均可使用 /warn、/unwarn、/warns、/purge、/trust、/untrust。",
                List.of(
                        "调整上限（当前 " + s.warnLimit + " 次）##mod:warnLimit%%切换处罚（" + AdminModerationCommands.actionLabel(s.warnAction) + "）##mod:warnAction",
                        "返回工作台##mod:desk"));
    }

    private void antiAdSettings(AbsSender sender, Update update, String group) throws TelegramApiException {
        SuperAntiAdService.AntiAdPolicy p = superAntiAd.getPolicy(group);
        render(sender, update, "超强去广告\n总开关：" + (p.enabled ? "开启" : "关闭")
                + "\n隐藏超链接（text_link）：" + (p.blockHiddenLinks ? "开启" : "关闭")
                + "\n密集自定义表情拼字：" + (p.blockCustomEmoji ? "开启" : "关闭")
                + "\n内联 Bot / URL 按钮广告：" + (p.blockInlineBotAds ? "开启" : "关闭")
                + "\n外部引用 / Story 转发：" + (p.blockExternalAndStory ? "开启" : "关闭")
                + "\n账号画像（新号首条广告/违规昵称）：" + (p.blockProfileAds ? "开启" : "关闭")
                + "\n多群共享广告特征库：" + (p.useSharedBlacklist ? "开启" : "关闭")
                + "\n命中处置：" + SuperAntiAdService.punishActionLabel(p.punishAction)
                + "\n\n管理员与 /trust 信任白名单不受影响。私聊可用 /adadd 类型 内容 [1|2]、/addel 编号、/adlist 维护共享库。",
                List.of(
                        (p.enabled ? "关闭总开关" : "开启总开关") + "##mod:ad:enabled%%处置：" + SuperAntiAdService.punishActionLabel(p.punishAction) + "##mod:ad:action",
                        (p.blockHiddenLinks ? "关" : "开") + "隐藏链接##mod:ad:links%%" + (p.blockCustomEmoji ? "关" : "开") + "表情拼字##mod:ad:emoji",
                        (p.blockInlineBotAds ? "关" : "开") + "内联按钮##mod:ad:inline%%" + (p.blockExternalAndStory ? "关" : "开") + "外引/Story##mod:ad:external",
                        (p.blockProfileAds ? "关" : "开") + "账号画像##mod:ad:profile%%" + (p.useSharedBlacklist ? "关" : "开") + "共享黑名单##mod:ad:shared",
                        "返回工作台##mod:desk"));
    }

    private void dryRunSettings(AbsSender sender, Update update, String group) throws TelegramApiException {
        boolean enabled = dryRun.enabled(group);
        StringBuilder text = new StringBuilder("群管试运行\n");
        text.append("当前状态：").append(enabled ? "已开启" : "已关闭");
        text.append("\n开启后，自动违规规则只记录预计处置。入群验证、Anti-Raid 和人工管理继续执行。");
        text.append("\n\n最近 10 条试运行命中\n");
        List<AuditLog> hits = dryRun.latest(group);
        if (hits.isEmpty()) text.append("暂无记录");
        for (AuditLog hit : hits) {
            text.append(hit.getCreatetime()).append(" · ").append(hit.getReason());
            if (hit.getUserid() != null) text.append(" · 对象 ").append(hit.getUserid());
            if (hit.getMessageId() != null) text.append(" · 消息 #").append(hit.getMessageId());
            text.append("\n");
        }
        render(sender, update, text.toString(), List.of(
                enabled ? "关闭试运行##mod:dryRunInspect" : "开启试运行##mod:dryRunOn",
                "刷新##mod:dryRun%%返回工作台##mod:desk"));
    }

    private void render(AbsSender sender, Update update, String text, List<String> buttons) throws TelegramApiException {
        KeywordsFormat view = new KeywordsFormat();
        String user = update.getCallbackQuery().getFrom().getId().toString();
        String[] section = text.split("\n", 2);
        view.setReplyText(top.rezeguard.utils.ManagementMenu.header(section[0],
                sessions.getGroupNameForUser(user), sessions.getGroupIdForUser(user))
                + (section.length == 2 ? top.rezeguard.utils.ManagementMenu.escape(section[1]) : ""));
        view.setKeywordsButtons(buttons);
        EditMessageText edit = content.editResponseMessage(update, view, "html");
        edit.setDisableWebPagePreview(true);
        try {
            sender.execute(edit);
        } catch (org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException e) {
            if (!Integer.valueOf(400).equals(e.getErrorCode()) || e.getApiResponse() == null
                    || !e.getApiResponse().contains("message is not modified")) throw e;
        }
    }

    private String suffix(String feedback) {
        return feedback.isEmpty() ? "" : "\n\n" + feedback;
    }
}
