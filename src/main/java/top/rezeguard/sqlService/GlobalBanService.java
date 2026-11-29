package top.rezeguard.sqlService;

import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import top.rezeguard.entity.GlobalBan;
import top.rezeguard.mapper.GlobalBanMapper;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 跨群联动封禁( 联动封禁设计):
 * 本地 globalban 表 + CAS 公共反垃圾名单(api.cas.chat)。
 * 写入点:AI 违规≥5 永禁、flood 阶梯永禁;读取点:入群事件前置检查。
 * 群级开关:globalbanflag(联动封禁)、cascheckflag(CAS 公库检查)。
 */
@Slf4j
@Service
@Transactional
public class GlobalBanService {

    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * CAS 检查结果缓存上限,防止长期运行内存无限增长。
     */
    private static final int CAS_CACHE_MAX_SIZE = 50000;

    private static final String CAS_CHECK_URL = "https://api.cas.chat/check?user_id=";

    private final OkHttpClient casClient = new OkHttpClient.Builder()
            .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .build();

    private final ConcurrentHashMap<String, Boolean> casCache = new ConcurrentHashMap<>();

    @Autowired
    private GlobalBanMapper globalBanMapper;

    /**
     * 写入联动封禁记录(幂等,已存在则跳过)。
     */
    public boolean addGlobalBan(String userId, String reason, String sourceGroupId) {
        try {
            if (globalBanMapper.countByUserId(userId) > 0) {
                return false;
            }
            GlobalBan globalBan = new GlobalBan();
            globalBan.setUserid(userId);
            globalBan.setReason(reason);
            globalBan.setSourcegroupid(sourceGroupId);
            globalBan.setCreatetime(LocalDateTime.now().format(FORMATTER));
            globalBanMapper.insert(globalBan);
            return true;
        } catch (Exception e) {
            log.error("写入联动封禁失败: uid={}, sourceGid={}", userId, sourceGroupId, e);
            return false;
        }
    }

    /**
     * 查询用户是否在本地联动封禁名单。
     */
    public GlobalBan getGlobalBan(String userId) {
        try {
            return globalBanMapper.selByUserId(userId);
        } catch (Exception e) {
            log.error("查询联动封禁失败: uid={}", userId, e);
            return null;
        }
    }

    /**
     * 检查 CAS 公共反垃圾名单(api.cas.chat),带内存缓存。
     * 返回 true 表示该用户被 CAS 判定为广告号/惯犯。
     */
    public boolean isCasBanned(String userId) {
        Boolean cached = casCache.get(userId);
        if (cached != null) {
            return cached;
        }
        boolean banned = false;
        try {
            Request request = new Request.Builder().url(CAS_CHECK_URL + userId).build();
            try (Response response = casClient.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    String body = response.body().string();
                    // CAS 命中返回 {"ok":true,"result":{...}},未命中返回 {"ok":false} 或 404
                    banned = body.contains("\"ok\":true") || body.contains("\"ok\": true");
                }
            }
        } catch (Exception e) {
            log.warn("CAS 检查失败,按未命中处理: uid={}, 原因: {}", userId, e.getMessage());
            return false;
        }
        if (casCache.size() >= CAS_CACHE_MAX_SIZE) {
            casCache.clear();
        }
        casCache.put(userId, banned);
        return banned;
    }
}
