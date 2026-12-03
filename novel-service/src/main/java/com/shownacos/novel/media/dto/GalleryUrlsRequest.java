package com.shownacos.novel.media.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 多图直链请求：用于反爬站点手动复制图片地址后直接预览 / 打包。
 */
@Data
public class GalleryUrlsRequest {

    @NotEmpty(message = "请至少填写一个图片地址")
    private List<String> urls;
}
