package com.shownacos.novel.generate.vo;

import lombok.Data;

/**
 * 可选工作流：来自 ComfyUI 用户目录里保存的 JSON。
 */
@Data
public class WorkflowOptionVO {

    /** 文件标识（ComfyUI userdata 里的相对路径） */
    private String id;

    /** 展示名（去掉 .json） */
    private String name;

    /** 输出类型：image / video */
    private String kind;

    /** 是否需要输入图片（img2img / img2video） */
    private boolean needsImage;

    private int nodeCount;

    /** 来源：comfy（ComfyUI 里保存的）/ local（页面导入保存在服务端的） */
    private String source = "comfy";
}
