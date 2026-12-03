package com.shownacos.novel.generate.prompt;

import com.fasterxml.jackson.databind.JsonNode;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 外部视觉大模型实现：智谱 GLM-4V / 通义 Qwen-VL（都是 OpenAI 兼容的 chat/completions 协议）。
 */
@Slf4j
@Service
public class LlmImageToPromptServiceImpl implements ImageToPromptService {

    private static final String PROMPT = "请详细描述这张图片中人物的外貌、动作、穿着以及背景场景。"
            + "输出一段可以直接用于 AI 绘画的英文提示词，以逗号分隔，不要输出其他任何解释。";

    private static final String ZHIPU_URL = "https://open.bigmodel.cn/api/paas/v4/chat/completions";
    private static final String QWEN_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions";

    private final VisionProperties properties;
    private final RestClient restClient;

    public LlmImageToPromptServiceImpl(VisionProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        Duration timeout = Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds()));
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public String extractPrompt(MultipartFile file) {
        if (!properties.isConfigured()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "未配置 ai.vision.api-key，无法调用视觉大模型");
        }
        String dataUrl = toDataUrl(file);
        Map<String, Object> imagePart = Map.of("type", "image_url",
                "image_url", Map.of("url", dataUrl));
        Map<String, Object> textPart = Map.of("type", "text", "text", PROMPT);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model());
        body.put("temperature", 0.2);
        body.put("messages", List.of(Map.of("role", "user", "content", List.of(textPart, imagePart))));

        JsonNode response = restClient.post()
                .uri(endpoint())
                .header("Authorization", "Bearer " + properties.getApiKey().trim())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class);

        String text = readContent(response);
        if (text.isBlank()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "视觉大模型未返回提示词");
        }
        log.info("视觉大模型解析完成：provider={}，长度={}", provider(), text.length());
        return clean(text);
    }

    /** 组装 base64 data URL，provider 支持 png / jpeg / webp 等常见格式 */
    private String toDataUrl(MultipartFile file) {
        try {
            String contentType = file.getContentType();
            if (contentType == null || !contentType.startsWith("image/")) {
                contentType = "image/png";
            }
            return "data:" + contentType + ";base64,"
                    + Base64.getEncoder().encodeToString(file.getBytes());
        } catch (IOException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "读取上传图片失败：" + e.getMessage());
        }
    }

    /** 部分模型返回字符串，部分返回分段数组，这里都兼容 */
    private String readContent(JsonNode response) {
        JsonNode content = response == null ? null
                : response.path("choices").path(0).path("message").path("content");
        if (content == null || content.isMissingNode() || content.isNull()) {
            return "";
        }
        if (content.isTextual()) {
            return content.asText("");
        }
        List<String> parts = new ArrayList<>();
        if (content.isArray()) {
            for (JsonNode part : content) {
                String value = part.path("text").asText("");
                if (!value.isBlank()) {
                    parts.add(value);
                }
            }
        }
        return String.join(" ", parts);
    }

    /** 去掉代码块、解释性前缀与多余换行，只保留一行提示词 */
    private String clean(String text) {
        String value = text.trim()
                .replace("```", "")
                .replaceAll("(?i)^(prompt|提示词)\\s*[:：]", "")
                .replaceAll("\\s*\\n+\\s*", ", ")
                .trim();
        return value.replaceAll(",\\s*,", ",").replaceAll("[,\\s]+$", "");
    }

    private String provider() {
        return properties.getProvider() == null ? "zhipu" : properties.getProvider().toLowerCase(Locale.ROOT);
    }

    private String endpoint() {
        return "qwen".equals(provider()) ? QWEN_URL : ZHIPU_URL;
    }

    private String model() {
        return "qwen".equals(provider()) ? "qwen-vl-plus" : "glm-4v-flash";
    }
}
