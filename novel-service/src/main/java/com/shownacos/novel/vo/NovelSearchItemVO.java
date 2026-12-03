package com.shownacos.novel.vo;

import lombok.Data;

/**
 * 站内搜索命中的单本书籍。
 */
@Data
public class NovelSearchItemVO {

    private String title;

    private String author;

    private String coverUrl;

    private String intro;

    /** 书籍目录页地址，可直接用于解析目录与导入 */
    private String sourceUrl;
}
