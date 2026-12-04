package top.rezeguard.sqlService;

import lombok.extern.slf4j.Slf4j;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import top.rezeguard.entity.GlobalBan;
import top.rezeguard.mapper.GlobalBanMapper;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.concurrent.TimeUnit;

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
    private static final int CAS_CACHE_MAX_SIZE = 4096;

    private static final String CAS_CHECK_URL = "https://api.cas.chat/check?user_id=";

    private final OkHttpClient casClient = new OkHttpClient.Builder()
            .callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(false)
            .build();

    private final ObjectMapper casJson = new ObjectMapper();
    private final LinkedHashMap<String, Lookup> casCache = new LinkedHashMap<>(128, 0.75f, true);
    public enum CasStatus { BANNED, NOT_LISTED, UNAVAILABLE }
    private record Lookup(CasStatus status, long expiresAt) {}

    public static boolean casConfigured() {
        String key = System.getenv("REZE_CAS_API_KEY");
        String local = System.getProperty("reze.cas.local-api");
        return key != null && !key.isBlank()
                || local != null && local.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}/cas/check");
    }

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
            return lookupGlobalBan(userId);
        } catch (Exception e) {
            log.error("查询联动封禁失败: uid={}", userId, e);
            return null;
        }
    }

    public GlobalBan lookupGlobalBan(String userId) {
        return globalBanMapper.selByUserId(userId);
    }

    /**
     * 检查 CAS 公共反垃圾名单(api.cas.chat),带内存缓存。
     * 返回 true 表示该用户被 CAS 判定为广告号/惯犯。
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean isCasBanned(String userId) {
        return checkCas(userId) == CasStatus.BANNED;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public CasStatus checkCas(String userId) {
        if (userId == null || !userId.matches("[1-9][0-9]{0,18}")) return CasStatus.UNAVAILABLE;
        long now = Instant.now().getEpochSecond();
        synchronized (casCache) {
            Lookup cached = casCache.get(userId);
            if (cached != null && cached.expiresAt > now) return cached.status;
        }
        CasStatus status = CasStatus.UNAVAILABLE;
        try {
            String local = System.getProperty("reze.cas.local-api");
            if (local != null && !local.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}/cas/check")) {
                throw new IllegalArgumentException("Invalid local CAS endpoint");
            }
            String key = System.getenv("REZE_CAS_API_KEY");
            Request.Builder request = new Request.Builder().url((local == null ? CAS_CHECK_URL : local + "?user_id=") + userId);
            if (local == null && (key == null || key.isBlank())) return CasStatus.UNAVAILABLE;
            if (local == null) request.header("Authorization", "Bearer " + key.strip());
            try (Response response = casClient.newCall(request.build()).execute()) {
                if ((response.isSuccessful() || response.code() == 404) && response.body() != null) {
                    status = casStatus(response.code(), casJson.readTree(response.body().string()));
                }
            }
        } catch (Exception e) {
            log.debug("CAS 检查暂不可用：uid={}", userId);
        }
        if (status != CasStatus.UNAVAILABLE) {
            synchronized (casCache) {
                casCache.put(userId, new Lookup(status, now + 300));
                if (casCache.size() > CAS_CACHE_MAX_SIZE) casCache.remove(casCache.keySet().iterator().next());
            }
        }
        return status;
    }

    static CasStatus casStatus(int http, JsonNode body) {
        if (body == null || !body.path("ok").isBoolean()) return CasStatus.UNAVAILABLE;
        if (http == 200 && body.path("ok").booleanValue() && body.path("result").isObject()) return CasStatus.BANNED;
        int code = body.path("error_code").asInt(http == 404 ? 404 : 0);
        if (!body.path("ok").booleanValue() && (http == 200 && (code == 0 || code == 404)
                || http == 404 && code == 404)) return CasStatus.NOT_LISTED;
        return CasStatus.UNAVAILABLE;
    }
}
