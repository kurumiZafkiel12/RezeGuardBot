package top.rezeguard.sqlService;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import top.rezeguard.entity.AuditLog;
import top.rezeguard.mapper.AuditLogMapper;
import top.rezeguard.handleService.GovernanceFeed;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 处罚审计日志:记录 AI 审核/防flood/申诉等所有处罚动作,支持按月清理。
 */
@Slf4j
@Service
@Transactional
public class AuditLogService {

    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final int RETAIN_DAYS = 30;

    private volatile String lastCleanDay = "";

    @Autowired
    private AuditLogMapper auditLogMapper;
    @Autowired
    private GovernanceFeed governanceFeed;

    public void record(String groupId, String userId, String action, String reason, String modelReply, Integer messageId) {
        cleanOldRecordsDaily();
        AuditLog auditLog = new AuditLog();
        auditLog.setGroupid(groupId);
        auditLog.setUserid(userId);
        auditLog.setAction(action);
        auditLog.setReason(truncate(reason, 500));
        auditLog.setModelReply(truncate(modelReply, 1000));
        auditLog.setMessageId(messageId == null ? null : messageId.toString());
        auditLog.setCreatetime(LocalDateTime.now().format(FORMATTER));
        try {
            auditLogMapper.insert(auditLog);
        } catch (Exception e) {
            log.error("写入审计日志失败: gid={}, uid={}, action={}", groupId, userId, action, e);
            return;
        }
        if (auditLog.getRid() != null) governanceFeed.enqueue(groupId, auditLog.getRid());
    }

    public List<AuditLog> latestByGroup(String groupId, List<String> actions) {
        return auditLogMapper.latestByGroup(groupId, actions, 10);
    }

    public List<AuditLog> selRecentByGidAndUid(String groupId, String userId, int limit) {
        return auditLogMapper.selByGidAndUid(groupId, userId, limit);
    }

    /**
     * 每日首次写入时惰性触发一次清理,无需额外调度设施。
     */
    private void cleanOldRecordsDaily() {
        String today = LocalDate.now().toString();
        if (today.equals(lastCleanDay)) {
            return;
        }
        lastCleanDay = today;
        try {
            int deleted = cleanOldRecords(RETAIN_DAYS);
            if (deleted > 0) {
                log.info("审计日志清理完成,删除 {} 天前的 {} 条记录", RETAIN_DAYS, deleted);
            }
        } catch (Exception e) {
            log.error("审计日志定时清理失败", e);
        }
    }

    /**
     * 清理超过保留天数的审计日志。
     */
    public int cleanOldRecords(int retainDays) {
        String threshold = LocalDate.now().minusDays(retainDays).atStartOfDay().format(FORMATTER);
        return auditLogMapper.deleteOlderThan(threshold);
    }

    private String truncate(String input, int maxLength) {
        if (input == null || input.length() <= maxLength) {
            return input;
        }
        return input.substring(0, maxLength);
    }
}
