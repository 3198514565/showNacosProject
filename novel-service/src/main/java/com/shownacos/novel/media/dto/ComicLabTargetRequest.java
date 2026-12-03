package com.shownacos.novel.media.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 新增授权漫画靶场请求。
 */
@Data
public class ComicLabTargetRequest {

    /** 靶场名称，未填写时使用页面主机名 */
    private String name;

    /** 带数字作品 id 的漫画详情页示例地址 */
    @NotBlank(message = "作品示例地址不能为空")
    private String sampleUrl;

    /** 漫画 API 根地址，未填写时使用内置靶场 API */
    private String apiBase;

    /** 图片 CDN 主机名或 HTTPS 地址，多个地址使用英文逗号分隔 */
    private String imageHosts;

    /** 使用自定义靶场前必须确认已获得授权 */
    @NotNull(message = "必须确认授权")
    @AssertTrue(message = "必须确认授权")
    private Boolean authorizationConfirmed;
}
