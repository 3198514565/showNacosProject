package com.shownacos.novel.generate.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;

/**
 * 提交生成任务：一段文字 + 生成模式，后端自动分段后逐段调用 ComfyUI。
 */
@Data
public class GenerateRequest {

    @NotBlank(message = "请输入要生成的内容")
    private String text;

    /** 图片 / 视频 / 自动，默认图片 */
    private String mode = "image";

    /** 指定的 ComfyUI 工作流 id；不传则自动推荐 */
    private String workflow;

    /** 需要输入图片的工作流（img2img / img2video）使用的媒体库图片文件名 */
    private String imageName;

    /** 期望段数：0 表示由后端按字数自动判断 */
    private int segments;

    /** 图片宽度，0 表示使用默认值 */
    private int width;

    /** 图片高度，0 表示使用默认值 */
    private int height;

    /** 视频帧数，0 表示使用默认值 */
    private int frames;

    /** 随机种子，不传则随机 */
    private Long seed;

    private String projectName; // 项目分类名称

    private String refImage;
    private Double denoise = 0.6;
    private String negativeText;

    /**
     * 参考图的原始像素尺寸，提交时由后端从 ComfyUI 读出来填上。
     * 图生图要靠它做「等比缩放 + 补边」，不算出来就只能拉伸变形。
     */
    private Integer refWidth;
    private Integer refHeight;

    /**
     * 保脸模式：按提示词生成新画面，再用 refImage 里的脸替换。
     * 需要本机 ComfyUI 安装 ReActor（custom_nodes/ComfyUI-ReActor）。
     */
    private boolean faceSwap = false;

    /**
     * 双人同框时，两个角色的独立提示词（按顺序：左半区 / 右半区）。
     * 后端会用 ConditioningSetAreaPercentage 把两人的外貌条件物理隔离到画面左右两半，
     * 避免 SD 注意力机制把男女外貌/服装串扰在一起。非双人模式留空即可。
     */
    private List<String> characterPrompts;
}
