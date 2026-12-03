package com.shownacos.novel.generate.dto;

import lombok.Data;

/**
 * 工作流推荐请求：根据输入内容与模式，给一个默认工作流建议。
 */
@Data
public class WorkflowRecommendRequest {

    private String text;

    /** image / video / auto */
    private String mode = "auto";

    /** 是否已经选了输入图片（决定推荐 img2img 还是 txt2img） */
    private boolean hasImage;
}
