package com.shownacos.novel.media.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 保存到媒体库的请求：由后端抓取后再落盘，页面与下载保持一致
 */
@Data
public class MediaLibrarySaveRequest {

    @NotBlank(message = "请填写资源地址")
    private String url;

    /** 站点页面地址，部分站点需要 Referer 才放行 */
    private String referer;

    /** image / video */
    private String kind = "image";
}
