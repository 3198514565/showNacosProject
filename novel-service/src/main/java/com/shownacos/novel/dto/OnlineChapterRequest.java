package com.shownacos.novel.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 在线阅读章节正文请求。
 */
@Data
public class OnlineChapterRequest {

    /** 章节正文页地址 */
    @NotBlank(message = "章节地址不能为空")
    private String url;

    /** 可选：正文容器选择器，例如 #content */
    private String contentSelector;
}
