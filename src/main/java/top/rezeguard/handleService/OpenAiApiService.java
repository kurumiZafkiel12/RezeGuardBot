package top.rezeguard.handleService;

import com.alibaba.fastjson2.JSONReader;
import com.unfbx.chatgpt.OpenAiClient;
import com.unfbx.chatgpt.entity.chat.ChatChoice;
import com.unfbx.chatgpt.entity.chat.ChatCompletion;
import com.unfbx.chatgpt.entity.chat.Message;
import com.unfbx.chatgpt.entity.chat.ResponseFormat;
import com.unfbx.chatgpt.interceptor.DynamicKeyOpenAiAuthInterceptor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import top.rezeguard.entity.BaseInfo;
import top.rezeguard.entity.DeepSeekChatCompletion;

import java.util.Collections;
import java.util.List;

@Slf4j
@Service
public class OpenAiApiService {

    @Autowired
    private AiPromptRules aiPromptRules;

    private OpenAiClient createOpenAiClient() {
        List<String> list = BaseInfo.getOpenAIApiKey().toJavaList(String.class, JSONReader.Feature.SupportArrayToBean);

        return OpenAiClient.builder()
                .apiKey(list)
                .authInterceptor(new DynamicKeyOpenAiAuthInterceptor())
                .apiHost(BaseInfo.getOpenAIApiHost())
                .build();
    }

    public List<ChatChoice> getOpenAiAnalyzeResult(String text) {
        final int MAX_RETRIES = 5;
        int attempt = 0;

        while (attempt < MAX_RETRIES) {
            try {
                String content = String.format(aiPromptRules.loadRules() + AiPromptRules.OUTPUT_TEMPLATE, truncateString(text, BaseInfo.getAiMaxInputLen()));
                Message message = Message.builder().role(Message.Role.SYSTEM).content(content).build();
                ChatCompletion chatCompletion = createChatCompletion(message);
                List<ChatChoice> choices = createOpenAiClient().chatCompletion(chatCompletion).getChoices();
                if (isEmptyResult(choices)) {
                    throw new IllegalStateException("AI返回内容为空");
                }
                return choices;
            } catch (Exception e) {
                attempt++;
                log.error("OpenAI分析失败，尝试次数：{}，原因：{}", attempt, e.getMessage(), e);
                if (attempt >= MAX_RETRIES) {
                    log.error("达到最大尝试次数，停止重试。");
                    return Collections.emptyList();  // 返回一个空的列表
                }
            }
        }

        return Collections.emptyList();  // 当达到最大尝试次数时返回空列表
    }

    private ChatCompletion createChatCompletion(Message message) {
        DeepSeekChatCompletion chatCompletion = new DeepSeekChatCompletion();
        chatCompletion.setModel(BaseInfo.getOpenAIModel());
        chatCompletion.setMaxTokens(1000);
        chatCompletion.setTemperature(0.2);
        chatCompletion.setTopP(1.0);
        chatCompletion.setPresencePenalty(0);
        chatCompletion.setFrequencyPenalty(0);
        // thinking 字段为 DeepSeek 专有,其他供应商(GLM/Ollama等)可能拒绝未知字段
        if (isDeepSeekProvider()) {
            chatCompletion.setThinking(Collections.singletonMap("type", "disabled"));
        }
        chatCompletion.setResponseFormat(
                ResponseFormat.builder()
                        .type(ResponseFormat.Type.JSON_OBJECT.getName())
                        .build()
        );
        chatCompletion.setMessages(Collections.singletonList(message));
        return chatCompletion;
    }

    private boolean isDeepSeekProvider() {
        String host = BaseInfo.getOpenAIApiHost();
        String model = BaseInfo.getOpenAIModel();
        boolean hostMatch = host != null && host.contains("deepseek");
        boolean modelMatch = model != null && model.toLowerCase().contains("deepseek");
        return hostMatch || modelMatch;
    }

    private boolean isEmptyResult(List<ChatChoice> choices) {
        if (choices == null || choices.isEmpty() || choices.get(0).getMessage() == null) {
            return true;
        }

        String responseContent = choices.get(0).getMessage().getContent();
        return responseContent == null || responseContent.trim().isEmpty();
    }

    private String truncateString(String input, int maxLength) {
        if (input == null || input.length() <= maxLength) {
            return input;
        }
        return input.substring(0, maxLength);
    }
}
