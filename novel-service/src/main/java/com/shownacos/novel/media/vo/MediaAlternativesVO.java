package com.shownacos.novel.media.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 换源结果：同一部作品在其他公开站点上的候选来源。
 */
@Data
public class MediaAlternativesVO {

    /** 实际用于检索的作品名 */
    private String keyword;

    /** 原始页面地址 */
    private String sourceUrl;

    /** 原始页面标题 */
    private String sourceTitle;

    /** 原始页面是否是 VIP / 付费内容 */
    private boolean paywalled;

    private List<ItemVO> items = new ArrayList<>();

    private List<String> warnings = new ArrayList<>();

    @Data
    public static class ItemVO {

        private String title;

        private String url;

        /** 来源站点域名 */
        private String host;

        /** template：站内搜索模板命中；search：搜索引擎结果 */
        private String source;

        /** 封面（模板搜索结果常带封面，搜索引擎结果一般为空） */
        private String cover;
    }
}
