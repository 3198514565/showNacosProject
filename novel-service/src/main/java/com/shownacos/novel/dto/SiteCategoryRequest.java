package com.shownacos.novel.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 站点分类查询：传入站点地址，返回该站点导航里的分类。
 */
@Data
public class SiteCategoryRequest {

    @NotBlank(message = "站点地址不能为空")
    private String siteUrl;
}
