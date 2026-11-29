package top.rezeguard.scheduledTasks;


import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.telegram.telegrambots.meta.bots.AbsSender;
import top.rezeguard.entity.GroupInfoWithBLOBs;
import top.rezeguard.entity.KeywordsFormat;
import top.rezeguard.sqlService.GroupInfoService;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
public class HandleOption {

    @Autowired
    private SchedulerService schedulerService;

    @Autowired
    private GroupInfoService groupInfoService;

    public void ruleHandle(AbsSender sender, String groupId, String groupName, String keyWords) {
        schedulerService.clearAllJobs(groupId, groupName);
        if (!StringUtils.hasText(keyWords)) {
            return;
        }
        GroupInfoWithBLOBs groupInfoWithBLOBs = groupInfoService.selAllByGroupId(groupId);
        if (groupInfoWithBLOBs == null) {
            return;
        }
        String[] rawRules = keyWords.split("\\n{2,}");
        for (int i = 0; i < rawRules.length; i++) {
            String rawRule = rawRules[i].trim();
            if (rawRule.isEmpty()) {
                continue;
            }
            try {
                KeywordsFormat rule = new KeywordsFormat(rawRule);
                Map<String, String> currentMap = rule.getRuleMap();
                if (currentMap.containsKey("crontabOption")) {
                    Map<String, Object> jobMap = new ConcurrentHashMap<>();
                    jobMap.put("sender", sender);
                    jobMap.put("groupId", groupId);
                    jobMap.put("groupName", groupName);
                    if (rule.getVideoUrl() != null) {
                        jobMap.put("videoUrl", rule.getVideoUrl());
                    } else if (rule.getPhotoUrl() != null) {
                        jobMap.put("photoUrl", rule.getPhotoUrl());
                    }
                    jobMap.put("keyButtons", rule.getKeywordsButtons());
                    String[] content = currentMap.get("crontabOption").split("、");
                    jobMap.put("text", content[1]);
                    jobMap.put("delMessageTime", Integer.parseInt(content[2]));
                    if (content.length == 3) {
                        if ("AllowMedia".equalsIgnoreCase(content[0]) && "open".equals(groupInfoWithBLOBs.getNightmodeflag())) {
                            schedulerService.updateTrigger(rule.getReplyText(), AllowMedia.class, content[0] + "job" + "_" + groupId + "_" + i, content[0] + "group" + "_" + groupId + "_" + i, jobMap);
                        } else if ("ForBidMedia".equalsIgnoreCase(content[0]) && "open".equals(groupInfoWithBLOBs.getNightmodeflag())) {
                            schedulerService.updateTrigger(rule.getReplyText(), ForBidMedia.class, content[0] + "job" + "_" + groupId + "_" + i, content[0] + "group" + "_" + groupId + "_" + i, jobMap);
                        } else if ("OnlySendMessage".equalsIgnoreCase(content[0]) && "open".equals(groupInfoWithBLOBs.getCrontabflag())) {
                            schedulerService.updateTrigger(rule.getReplyText(), OnlySendMessage.class, content[0] + "job" + "_" + groupId + "_" + i, content[0] + "group" + "_" + groupId + "_" + i, jobMap);
                        } else if ("SendWordCloud".equalsIgnoreCase(content[0]) && "open".equals(groupInfoWithBLOBs.getCrontabflag())) {
                            schedulerService.updateTrigger(rule.getReplyText(), SendWordCloud.class, content[0] + "job" + "_" + groupId + "_" + i, content[0] + "group" + "_" + groupId + "_" + i, jobMap);
                        }
                    } else if (content.length == 4) {
                        if ("AllowMedia".equalsIgnoreCase(content[0]) && "open".equals(groupInfoWithBLOBs.getNightmodeflag())) {
                            schedulerService.updateTrigger(rule.getReplyText(), AllowMedia.class, content[0] + "job" + "_" + groupId + "_" + i, content[0] + "group" + "_" + groupId + "_" + i, jobMap, content[3]);
                        } else if ("ForBidMedia".equalsIgnoreCase(content[0]) && "open".equals(groupInfoWithBLOBs.getNightmodeflag())) {
                            schedulerService.updateTrigger(rule.getReplyText(), ForBidMedia.class, content[0] + "job" + "_" + groupId + "_" + i, content[0] + "group" + "_" + groupId + "_" + i, jobMap, content[3]);
                        } else if ("OnlySendMessage".equalsIgnoreCase(content[0]) && "open".equals(groupInfoWithBLOBs.getCrontabflag())) {
                            schedulerService.updateTrigger(rule.getReplyText(), OnlySendMessage.class, content[0] + "job" + "_" + groupId + "_" + i, content[0] + "group" + "_" + groupId + "_" + i, jobMap, content[3]);
                        } else if ("SendWordCloud".equalsIgnoreCase(content[0]) && "open".equals(groupInfoWithBLOBs.getCrontabflag())) {
                            schedulerService.updateTrigger(rule.getReplyText(), SendWordCloud.class, content[0] + "job" + "_" + groupId + "_" + i, content[0] + "group" + "_" + groupId + "_" + i, jobMap, content[3]);
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("Failed to schedule rule index={} for groupId={}, skipping broken rule", i, groupId, e);
            }
        }
    }
}
