package com.shownacos.novel.generate.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 内容生成（调用本机 ComfyUI）相关参数。
 */
@Data
@Component
@ConfigurationProperties(prefix = "novel.generate")
public class GenerateProperties {

    /** 本机 ComfyUI 地址 */
    private String comfyUrl = "http://127.0.0.1:8188";

    /** 轮询生成结果的间隔（毫秒） */
    private int pollIntervalMs = 2000;

    /** 单张图片的生成超时（毫秒） */
    private long imageTimeoutMs = 300_000;

    /** 单个视频的生成超时（毫秒），视频明显更慢 */
    private long videoTimeoutMs = 900_000;

    /** 长文本自动分段时，允许的最大段数（即最多生成几张 / 几个视频） */
    private int maxSegments = 9;

    /** 内存中保留的最近任务数 */
    private int maxJobs = 20;
}
