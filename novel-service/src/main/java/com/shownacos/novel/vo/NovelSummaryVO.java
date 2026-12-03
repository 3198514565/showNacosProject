package com.shownacos.novel.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 书架列表项。
 */
@Data
public class NovelSummaryVO {

    private Long id;

    private String title;

    private String author;

    private String intro;

    private Integer chapterCount;

    private Integer wordCount;

    private String sourceUrl;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
