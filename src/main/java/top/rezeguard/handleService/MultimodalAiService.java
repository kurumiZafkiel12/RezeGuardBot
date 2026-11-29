package top.rezeguard.handleService;

import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import top.rezeguard.entity.BaseInfo;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 多模态图片审核服务:直接把媒体缩略图发给任意 OpenAI 兼容的视觉模型
 * (GLM-4V/Qwen-VL/GPT-4o/Ollama 视觉模型等),替代 Google Vision 的 SafeSearch+OCR。
 * 端点为完整 URL 配置(visionApiUrl),以兼容 GLM 等 /v4 路径的供应商。
 */
@Slf4j
@Service
public class MultimodalAiService {

    private static final int MAX_RETRIES = 3;

    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build();

    private final AtomicInteger keyIndex = new AtomicInteger(0);

    @Autowired
    private AiPromptRules aiPromptRules;

    @Data
    public static class AiVerdict {
        private boolean valid = false;
        private int spamChance = -1;
        private String spamReason = "";
        private String rawReply = "";
    }

    /**
     * 审核一张图片,返回违规判定;调用失败时返回 valid=false(调用方按 fail-open 处理)。
     */
    public AiVerdict analyzeImages(List<File> imageFiles, String caption, String userName) {
        AiVerdict verdict = new AiVerdict();
        try {
            if (imageFiles.isEmpty()) return verdict;
            StringBuilder userText = new StringBuilder();
            userText.append("你正在审核聊天群组。用户 ").append(userName).append(" 连续发送了以下内容，请结合所有图片和文字判断");
            if (caption != null && !caption.trim().isEmpty()) {
                userText.append("，图片附带的文字说明：").append(caption);
            }
            userText.append("。").append(aiPromptRules.loadRules()).append(AiPromptRules.MEDIA_OUTPUT_TEMPLATE);

            JSONObject requestBody = new JSONObject();
            requestBody.put("model", BaseInfo.getVisionModel());
            requestBody.put("temperature", 0.2);
            requestBody.put("max_tokens", 500);

            JSONObject systemMessage = new JSONObject();
            systemMessage.put("role", "system");
            systemMessage.put("content", "你是聊天群组的图片内容审核助手,严格识别色情低俗、赌博、诈骗、引流广告等违规图片。");

            JSONObject textPart = new JSONObject();
            textPart.put("type", "text");
            textPart.put("text", userText.toString());
            JSONArray userContent = new JSONArray();
            userContent.add(textPart);
            for (File imageFile : imageFiles) {
                String dataUri = buildImageDataUri(imageFile);
                if (dataUri == null) continue;
                JSONObject imagePart = new JSONObject();
                imagePart.put("type", "image_url");
                imagePart.put("image_url", new JSONObject().fluentPut("url", dataUri));
                userContent.add(imagePart);
            }
            if (userContent.size() == 1) return verdict;
            JSONObject userMessage = new JSONObject();
            userMessage.put("role", "user");
            userMessage.put("content", userContent);

            requestBody.put("messages", new JSONArray().fluentAdd(systemMessage).fluentAdd(userMessage));

            int attempt = 0;
            while (attempt < MAX_RETRIES) {
                attempt++;
                try {
                    String reply = callVisionApi(requestBody.toJSONString());
                    verdict.setRawReply(reply);
                    if (reply == null || reply.trim().isEmpty()) {
                        log.warn("多模态AI返回内容为空,尝试次数: {}", attempt);
                        continue;
                    }
                    JSONObject jsonObject = parseJsonReply(reply);
                    if (jsonObject == null) {
                        log.warn("多模态AI返回内容不是合法JSON,跳过。返回内容: {}", reply);
                        continue;
                    }
                    Integer spamChance = jsonObject.getInteger("spamChance");
                    if (spamChance == null || spamChance < 0 || spamChance > 10) {
                        log.warn("多模态AI返回JSON缺少spamChance,跳过。返回内容: {}", jsonObject);
                        continue;
                    }
                    verdict.setSpamChance(spamChance);
                    String spamReason = jsonObject.getString("spamReason");
                    verdict.setSpamReason(spamReason == null ? "" : spamReason);
                    verdict.setValid(true);
                    return verdict;
                } catch (Exception e) {
                    log.error("多模态AI分析失败,尝试次数: {},原因: {}", attempt, e.getMessage(), e);
                }
            }
            return verdict;
        } catch (Exception e) {
            log.error("多模态AI审核流程异常", e);
            return verdict;
        }
    }

    private String callVisionApi(String jsonBody) throws IOException {
        List<String> keys = BaseInfo.getVisionApiKey().toJavaList(String.class);
        if (keys == null || keys.isEmpty() || keys.get(0) == null || keys.get(0).trim().isEmpty()) {
            throw new IOException("visionApiKey 未配置");
        }
        String key = keys.get(Math.floorMod(keyIndex.getAndIncrement(), keys.size())).trim();

        Request request = new Request.Builder()
                .url(BaseInfo.getVisionApiUrl())
                .addHeader("Authorization", "Bearer " + key)
                .addHeader("Content-Type", "application/json")
                .post(RequestBody.create(jsonBody, MediaType.parse("application/json; charset=utf-8")))
                .build();

        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("视觉模型调用失败: HTTP " + response.code());
            }
            if (response.body() == null) {
                throw new IOException("视觉模型返回空响应体");
            }
            JSONObject responseObject = JSONObject.parseObject(response.body().string());
            JSONArray choices = responseObject.getJSONArray("choices");
            if (choices == null || choices.isEmpty()) {
                throw new IOException("视觉模型返回缺少choices");
            }
            JSONObject message = choices.getJSONObject(0).getJSONObject("message");
            return message == null ? null : message.getString("content");
        }
    }

    /**
     * 兼容部分模型把 JSON 包在 markdown 代码块里的情况。
     */
    private JSONObject parseJsonReply(String reply) {
        String content = reply.trim();
        if (content.contains("```")) {
            int start = content.indexOf("```");
            int bodyStart = content.indexOf('\n', start);
            int end = content.indexOf("```", start + 3);
            if (bodyStart >= 0 && end > bodyStart) {
                content = content.substring(bodyStart + 1, end).trim();
            }
        }
        int braceStart = content.indexOf('{');
        int braceEnd = content.lastIndexOf('}');
        if (braceStart >= 0 && braceEnd > braceStart) {
            content = content.substring(braceStart, braceEnd + 1);
        }
        try {
            return JSONObject.parseObject(content);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 读取图片并按真实字节嗅探 MIME,构造 data URI。
     */
    private String buildImageDataUri(File imageFile) {
        byte[] bytes;
        try (InputStream is = new FileInputStream(imageFile)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = is.read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
            }
            bytes = buffer.toByteArray();
        } catch (IOException e) {
            log.error("读取图片文件失败", e);
            return null;
        }
        if (bytes.length < 4) {
            return null;
        }
        String mime;
        if ((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8) {
            mime = "image/jpeg";
        } else if ((bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G') {
            mime = "image/png";
        } else if (bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F') {
            mime = "image/webp";
        } else if (bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F') {
            mime = "image/gif";
        } else {
            mime = "image/jpeg";
        }
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    /**
     * 下载 Telegram 文件到临时文件(带重试),供多模态审核使用。
     */
    public File downloadFileWithOkHttp(String url) {
        final int maxBytes = 1024 * 1024;
        OkHttpClient downloader = new OkHttpClient.Builder().callTimeout(12, java.util.concurrent.TimeUnit.SECONDS).build();
        Request request = new Request.Builder().url(url).build();
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            File tempFile = null;
            boolean complete = false;
            try (Response response = downloader.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    log.warn("Telegram 媒体下载失败：HTTP {}，第 {} 次", response.code(), attempt);
                    continue;
                }
                if (response.body().contentLength() > maxBytes) return null;
                tempFile = Files.createTempFile("mmcheck-", ".img").toFile();
                try (FileOutputStream out = new FileOutputStream(tempFile);
                     InputStream in = response.body().byteStream()) {
                    byte[] buffer = new byte[4096];
                    int total = 0;
                    int size;
                    while ((size = in.read(buffer)) != -1) {
                        total += size;
                        if (total > maxBytes) return null;
                        out.write(buffer, 0, size);
                    }
                }
                complete = true;
                return tempFile;
            } catch (IOException e) {
                log.warn("Telegram 媒体下载失败：{}，第 {} 次", e.getClass().getSimpleName(), attempt);
            } finally {
                if (!complete && tempFile != null && !tempFile.delete()) {
                    log.warn("无法清理未完成的媒体下载");
                }
            }
        }
        return null;
    }
}
