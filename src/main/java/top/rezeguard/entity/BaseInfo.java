package top.rezeguard.entity;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.alibaba.fastjson2.JSONReader;
import org.telegram.telegrambots.meta.api.objects.User;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.List;

public class BaseInfo {
    private static final String CONFIG_PATH = String.valueOf(Paths.get("").toAbsolutePath().resolve("config.json"));
    private static final JSONObject CONFIG;

    static {
        try {
            CONFIG = readJson(CONFIG_PATH);
        } catch (IOException e) {
            throw new RuntimeException("加载配置文件失败 " + CONFIG_PATH, e);
        }
    }

    public static JSONObject readJson(String filePath) throws IOException {
        try (FileInputStream fileInputStream = new FileInputStream(filePath);
             InputStreamReader inputStreamReader = new InputStreamReader(fileInputStream, StandardCharsets.UTF_8);
             BufferedReader bufferedReader = new BufferedReader(inputStreamReader)) {

            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = bufferedReader.readLine()) != null) {
                sb.append(line);
            }
            return JSON.parseObject(sb.toString());
        }
    }

    public static String getConfigValue(String key, String subKey) {
        JSONObject subConfig = CONFIG.getJSONObject(key);
        return (subConfig != null) ? subConfig.getString(subKey) : null;
    }

    public static JSONObject getConfig(String key){
        return CONFIG.getJSONObject(key);
    }

    public static String getBotLimitStatus(){
        return getConfigValue("groupLimit", "status");
    }

    public static JSONArray getOpenAIApiKey(){
        return CONFIG.getJSONArray("openAIApiKey");
    }

    public static String getOpenAIModel() {
        String envModel = System.getenv("DEEPSEEK_MODEL");
        if (envModel != null && !envModel.trim().isEmpty()) {
            return envModel.trim();
        }

        String configModel = CONFIG.getString("openAIModel");
        if (configModel != null && !configModel.trim().isEmpty()) {
            return configModel.trim();
        }

        return "deepseek-v4-flash";
    }

    public static String getOpenAIApiHost() {
        String envHost = System.getenv("OPENAI_API_HOST");
        if (envHost != null && !envHost.trim().isEmpty()) {
            return envHost.trim();
        }
        String configHost = CONFIG.getString("openAIApiHost");
        if (configHost != null && !configHost.trim().isEmpty()) {
            return configHost.trim();
        }
        return "https://api.deepseek.com/";
    }

    public static int getAiMaxInputLen() {
        String envLen = System.getenv("AI_MAX_INPUT_LEN");
        String value = (envLen != null && !envLen.trim().isEmpty()) ? envLen.trim() : CONFIG.getString("aiMaxInputLen");
        try {
            if (value != null && !value.trim().isEmpty()) {
                return Integer.parseInt(value.trim());
            }
        } catch (NumberFormatException ignored) {
        }
        return 500;
    }

    public static String getAiPromptFile() {
        String envFile = System.getenv("AI_PROMPT_FILE");
        if (envFile != null && !envFile.trim().isEmpty()) {
            return envFile.trim();
        }
        String configFile = CONFIG.getString("aiPromptFile");
        if (configFile != null && !configFile.trim().isEmpty()) {
            return configFile.trim();
        }
        return "";
    }

    public static String getApiServer(){
        return CONFIG.getString("api-server");
    }

    public static List<String> getGroupWhiteList(){
       JSONObject groupLimit = getConfig("groupLimit");
       JSONArray whiteList = groupLimit.getJSONArray("whiteList");
       return whiteList.toJavaList(String.class, JSONReader.Feature.SupportArrayToBean);
    }

    public static String getBotMode(){
        return getConfigValue("botConfig", "mode");
    }

    private static volatile User telegramBot;

    public static void setTelegramBotIdentity(User bot) {
        telegramBot = bot;
    }

    public static String getBotName() {
        User bot = telegramBot;
        return bot != null && bot.getUserName() != null ? bot.getUserName() : getConfigValue("botConfig", "name");
    }

    public static Long getBotId() {
        User bot = telegramBot;
        return bot == null ? null : bot.getId();
    }

    public static boolean canJoinGroups() {
        User bot = telegramBot;
        return bot == null || !Boolean.FALSE.equals(bot.getCanJoinGroups());
    }

    public static String getBotToken() {
        return getConfigValue("botConfig", "token");
    }

    public static String getBotPath() {
        return getConfigValue("botConfig","path");
    }

    public static String getWebhookSecret() {
        String configured = System.getenv("REZE_WEBHOOK_SECRET");
        return configured != null && !configured.isBlank()
                ? configured : getConfigValue("botConfig", "secretToken");
    }

}
