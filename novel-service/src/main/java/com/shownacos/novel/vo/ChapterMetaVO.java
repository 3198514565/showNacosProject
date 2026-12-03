package com.shownacos.novel.vo;

import lombok.Data;

/**
 * 目录中的单个章节（不含正文，保证详情接口体积可控）。
 */
@Data
public class ChapterMetaVO {

    private Long id;

    private Integer chapterIndex;

    private String title;

    private Integer wordCount;
}
