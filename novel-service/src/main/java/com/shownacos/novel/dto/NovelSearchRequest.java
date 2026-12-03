package com.shownacos.novel.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 站内搜索请求：可以直接给定搜索地址模板，也可以只给站点地址由后端识别搜索框。
 */
@Data
public class NovelSearchRequest {

    /** 书名或作者关键词 */
    @NotBlank(message = "搜索关键词不能为空")
    private String keyword;

    /** 可选：站点地址，未填模板时用于自动识别搜索框 */
    private String siteUrl;

    /** 可选：搜索地址模板，必须包含 {keyword} 占位符，优先级高于站点地址 */
    private String searchUrlTemplate;

    /** 可选：返回结果上限，默认 20，最大 50 */
    private Integer limit;
}
