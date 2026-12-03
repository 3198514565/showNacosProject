package com.shownacos.novel.generate.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 分段预览请求：只做文字切分，不调用 ComfyUI。
 */
@Data
public class SplitRequest {

    @NotBlank(message = "请输入要生成的内容")
    private String text;

    /** 期望段数：0 表示自动 */
    private int segments;
}
