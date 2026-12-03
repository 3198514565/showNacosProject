package com.shownacos.novel.vo;

import lombok.Data;

import java.util.List;

/**
 * 目录解析预览结果，用于导入前确认解析是否正确。
 */
@Data
public class TocPreviewVO {

    private String title;

    private String author;

    private String intro;

    /** 实际抓取的目录页地址（跟随跳转后的地址） */
    private String sourceUrl;

    private Integer chapterCount;

    /** 是否为单页正文（未识别到目录） */
    private Boolean singlePage;

    /** 前若干个章节标题，便于确认解析结果 */
    private List<String> sampleTitles;

    /** 解析过程中的提示信息 */
    private List<String> warnings;
}
