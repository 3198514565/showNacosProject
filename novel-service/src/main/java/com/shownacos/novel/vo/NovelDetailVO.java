package com.shownacos.novel.vo;

import lombok.Data;

import java.util.List;

/**
 * 小说详情：元数据 + 完整目录。
 */
@Data
public class NovelDetailVO {

    private Long id;

    private String title;

    private String author;

    private String intro;

    private String sourceUrl;

    private Integer chapterCount;

    private Integer wordCount;

    private List<ChapterMetaVO> chapters;
}
