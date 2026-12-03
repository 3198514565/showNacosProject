package com.shownacos.novel.generate.prompt;

import lombok.Data;

/**
 * 图片提示词解析结果。
 */
@Data
public class ImagePromptVO {

    /** 解析出的提示词 */
    private String prompt;

    /** llm / local，便于前端提示当前走的是哪种策略 */
    private String source;

    /** 降级原因等附加信息 */
    private String message;
}
