package com.shownacos.novel.generate.vo;

import lombok.Data;

import java.util.List;

/**
 * 本机 ComfyUI 能力状态：是否可用、装了哪些模型。
 */
@Data
public class GenerateStatusVO {

    private boolean available;

    private String url;

    private String version;

    /** 图片生成是否可用（Z-Image / SD 系模型） */
    private boolean imageReady;

    /** 视频生成是否可用（LTXV 模型） */
    private boolean videoReady;

    /** 可用模型清单，便于排查 */
    private List<String> checkpoints;

    private List<String> imageModels;

    private List<String> videoModels;

    /** 不可用时的提示 */
    private String message;
}
