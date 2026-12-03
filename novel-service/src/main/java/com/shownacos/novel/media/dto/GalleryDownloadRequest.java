package com.shownacos.novel.media.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 图集打包下载请求。
 */
@Data
public class GalleryDownloadRequest {

    @NotBlank(message = "页面网址不能为空")
    private String url;

    /** 最多抓取的页数（含当前页），漫画连载可通过「下一页」连续抓取 */
    @Min(value = 1, message = "至少下载 1 页")
    @Max(value = 50, message = "单次最多打包 50 页")
    private Integer maxPages = 20;
}
