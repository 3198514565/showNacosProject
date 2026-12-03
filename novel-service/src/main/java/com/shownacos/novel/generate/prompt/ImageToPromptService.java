package com.shownacos.novel.generate.prompt;

import org.springframework.web.multipart.MultipartFile;

/**
 * 图片转提示词策略：外部视觉大模型与本地规则实现可互换。
 */
public interface ImageToPromptService {

    /**
     * 解析图片，返回可直接用于 AI 绘画的英文提示词。
     */
    String extractPrompt(MultipartFile file);
}
