package com.shownacos.novel.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 站内搜索结果。
 */
@Data
public class NovelSearchResultVO {

    private String keyword;

    /** 实际请求的搜索地址 */
    private String searchUrl;

    private String siteName;

    private Integer total;

    private List<NovelSearchItemVO> items = new ArrayList<>();
}
