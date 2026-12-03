package com.shownacos.novel.media.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 换源检索请求：给作品地址，或直接给作品名。
 */
@Data
public class MediaAlternativesRequest {

    /** 当前打不开 / 需要会员的作品（章节）地址 */
    private String url;

    /** 作品名：留空时由后端从 url 的页面标题自动提取 */
    private String keyword;

    /** 站内搜索地址模板列表，需包含 {keyword} 占位符 */
    private List<String> templates = new ArrayList<>();

    /** 常用站点地址列表：自动发现其站内搜索框再检索 */
    private List<String> sites = new ArrayList<>();
}
