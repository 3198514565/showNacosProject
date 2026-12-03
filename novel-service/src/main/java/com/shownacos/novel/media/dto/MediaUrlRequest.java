package com.shownacos.novel.media.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 媒体解析请求：一个页面地址即可。
 */
@Data
public class MediaUrlRequest {

    @NotBlank(message = "页面网址不能为空")
    private String url;
}
