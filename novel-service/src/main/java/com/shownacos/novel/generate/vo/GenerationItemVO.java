package com.shownacos.novel.generate.vo;

import lombok.Data;

/**
 * 单段文字的生成结果。
 */
@Data
public class GenerationItemVO {

    private int index;

    private String text;

    /** pending | running | done | failed */
    private String status = "pending";

    /** 这一张实际使用的种子，重试 / 再生成时可复用 */
    private Long seed;

    /** ComfyUI 的 prompt_id，用于失败后按历史记录找回已产出的文件 */
    private String promptId;

    /** 媒体库文件类型：image / video */
    private String kind;

    /** 媒体库文件名，页面用 /api/media/library/file 读取 */
    private String name;

    /** 生成完成后的可直接访问地址，前端可实时渲染 */
    private String fileUrl;

    private long size;

    private String error;

    /** 这一张是否还能「找回」：失败但 ComfyUI 留下过 prompt_id */
    private boolean recoverable;
}
