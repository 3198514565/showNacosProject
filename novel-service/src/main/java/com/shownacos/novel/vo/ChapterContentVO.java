package com.shownacos.novel.vo;

import lombok.Data;

/**
 * 章节正文，附带上一章 / 下一章 ID 便于阅读器翻页。
 */
@Data
public class ChapterContentVO {

    private Long id;

    private Long novelId;

    private Integer chapterIndex;

    private String title;

    private String content;

    private Integer wordCount;

    private Integer chapterCount;

    private Long prevChapterId;

    private Long nextChapterId;
}
