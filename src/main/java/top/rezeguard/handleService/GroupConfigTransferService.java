package top.rezeguard.handleService;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONWriter;
import org.springframework.stereotype.Service;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.sqlService.AuditLogService;
import top.rezeguard.sqlService.GroupInfoService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Exports a group's non-secret moderation configuration and copies protection templates across groups.
 */
@Service
public class GroupConfigTransferService {
    private final GroupInfoService groupInfoService;
    private final GroupGuardPolicyService guardPolicy;
    private final AdminModerationCommands adminCommands;
    private final ModerationRules moderationRules;
    private final AuditLogService audit;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SuperAntiAdService superAntiAd;

    public GroupConfigTransferService(GroupInfoService groupInfoService,
                                      GroupGuardPolicyService guardPolicy,
                                      AdminModerationCommands adminCommands,
                                      ModerationRules moderationRules,
                                      AuditLogService audit) {
        this.groupInfoService = groupInfoService;
        this.guardPolicy = guardPolicy;
        this.adminCommands = adminCommands;
        this.moderationRules = moderationRules;
        this.audit = audit;
    }

    public String exportSummary(String groupId) {
        GroupInfoWithBLOBs group = groupInfoService.selAllByGroupId(groupId);
        if (group == null) {
            return "未找到该群的配置记录。";
        }
        GroupGuardPolicyService.LockPolicy locks = guardPolicy.getPolicy(groupId);
        AdminModerationCommands.WarnSettings warns = adminCommands.getWarnSettings(groupId);
        ModerationRules.Policy rulePolicy = moderationRules.policy(groupId);
        List<ModerationRules.Rule> rules = moderationRules.list(groupId);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("groupId", groupId);
        snapshot.put("groupName", group.getGroupname());
        snapshot.put("captchaMode", group.getCaptchamode());
        snapshot.put("intoGroupCheck", group.getIntogroupcheckflag());
        snapshot.put("antiFloodFlag", group.getAntifloodflag());
        snapshot.put("antiFloodSetting", group.getAntifloodsetting());
        snapshot.put("antiRaidFlag", group.getAntiraidflag());
        snapshot.put("casCheckFlag", group.getCascheckflag());
        snapshot.put("globalBanFlag", group.getGlobalbanflag());
        snapshot.put("locks", Map.of(
                "links", locks.lockLinks,
                "forwards", locks.lockForwards,
                "stickers", locks.lockStickers,
                "voice", locks.lockVoice,
                "newcomerCooldownMinutes", locks.newcomerCooldownMinutes
        ));
        snapshot.put("warnings", Map.of(
                "limit", warns.warnLimit,
                "action", warns.warnAction,
                "expireDays", warns.expireDays
        ));
        if (superAntiAd != null) {
            SuperAntiAdService.AntiAdPolicy ad = superAntiAd.getPolicy(groupId);
            snapshot.put("superAntiAd", Map.of(
                    "enabled", ad.enabled,
                    "hiddenLinks", ad.blockHiddenLinks,
                    "customEmoji", ad.blockCustomEmoji,
                    "inlineBotAds", ad.blockInlineBotAds,
                    "externalAndStory", ad.blockExternalAndStory,
                    "profileAds", ad.blockProfileAds,
                    "sharedBlacklist", ad.useSharedBlacklist,
                    "punishAction", ad.punishAction
            ));
        }
        snapshot.put("moderationRules", Map.of(
                "observe", rulePolicy.observe,
                "duplicates", rulePolicy.duplicates,
                "rules", rules.stream().map(r -> r.kind + ":" + r.value).collect(Collectors.toList())
        ));
        return "群防护配置快照（可直接用 /copycfg " + groupId + " 复制到其他群）：\n"
                + JSON.toJSONString(snapshot, JSONWriter.Feature.PrettyFormat);
    }

    public String copyConfig(String sourceGroupId, String targetGroupId, long actor) {
        if (sourceGroupId.equals(targetGroupId)) {
            return "源群组与目标群组相同，无需复制。";
        }
        GroupInfoWithBLOBs source = groupInfoService.selAllByGroupId(sourceGroupId);
        GroupInfoWithBLOBs target = groupInfoService.selAllByGroupId(targetGroupId);
        if (source == null || target == null) {
            return "源群组或目标群组未绑定配置，无法复制。";
        }

        GroupInfoWithBLOBs patch = new GroupInfoWithBLOBs();
        patch.setAntifloodflag(source.getAntifloodflag());
        patch.setAntifloodsetting(source.getAntifloodsetting());
        patch.setAntiraidflag(source.getAntiraidflag());
        patch.setCascheckflag(source.getCascheckflag());
        patch.setGlobalbanflag(source.getGlobalbanflag());
        patch.setReportflag(source.getReportflag());
        patch.setClearinfoflag(source.getClearinfoflag());
        patch.setChannelspamflag(source.getChannelspamflag());
        if (!groupInfoService.updateSelectiveByChatId(patch, targetGroupId)) {
            return "复制群基础防护开关失败，请重试。";
        }

        guardPolicy.savePolicy(targetGroupId, actor, guardPolicy.getPolicy(sourceGroupId));
        adminCommands.saveWarnSettings(targetGroupId, actor, adminCommands.getWarnSettings(sourceGroupId));
        if (superAntiAd != null) {
            superAntiAd.savePolicy(targetGroupId, actor, superAntiAd.getPolicy(sourceGroupId));
        }

        ModerationRules.Policy sourceRulePolicy = moderationRules.policy(sourceGroupId);
        moderationRules.setMode(targetGroupId, actor, sourceRulePolicy.observe);
        moderationRules.setDuplicates(targetGroupId, actor, sourceRulePolicy.duplicates);
        int copiedRules = 0;
        for (ModerationRules.Rule rule : moderationRules.list(sourceGroupId)) {
            try {
                if (moderationRules.add(targetGroupId, actor, rule.kind, rule.value)) {
                    copiedRules++;
                }
            } catch (IllegalArgumentException ignored) {
                // Skip if target group reached rule cap or rule already exists.
            }
        }

        audit.record(targetGroupId, Long.toString(actor), "CONFIG_COPIED",
                "从群 " + sourceGroupId + " 复制防护配置（新增文字规则 " + copiedRules + " 条）", null, null);
        return "✅ 已将群 " + sourceGroupId + " 的防护配置（内容锁、新人冷却、警告规则、反垃圾开关及 " + copiedRules + " 条文字规则）复制到当前群。";
    }
}
