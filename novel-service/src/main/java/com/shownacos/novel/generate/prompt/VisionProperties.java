package com.shownacos.novel.generate.prompt;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 视觉大模型配置：未填 api-key 时自动走本地兜底实现。
 */
@Data
@Component
@ConfigurationProperties(prefix = "ai.vision")
public class VisionProperties {

    /** zhipu / qwen */
    private String provider = "zhipu";

    /** 留空则默认走本地降级实现 */
    private String apiKey = "";

    private int timeoutSeconds = 30;

    /** 是否配置了可用的 API Key */
    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }
}
