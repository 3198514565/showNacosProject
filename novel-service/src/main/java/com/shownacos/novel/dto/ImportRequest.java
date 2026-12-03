package com.shownacos.novel.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 网页导入请求。
 */
@Data
public class ImportRequest {

    /** 小说目录页（或单章正文页）地址 */
    @NotBlank(message = "页面网址不能为空")
    private String url;

    /** 可选：自定义书名，留空则从页面解析 */
    private String title;

    /** 可选：目录链接选择器，例如 #list a */
    private String tocSelector;

    /** 可选：正文容器选择器，例如 #content */
    private String contentSelector;

    /** 可选：本次最多导入章节数 */
    private Integer maxChapters;
}
