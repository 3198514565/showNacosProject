package com.shownacos.novel.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 在线阅读目录：不落库，直接返回章节链接供前端逐章抓取。
 */
@Data
public class OnlineTocVO {

    private String title;

    private String author;

    private String intro;

    /** 实际抓取的目录页地址（跟随跳转后的地址） */
    private String sourceUrl;

    /** 是否为单页正文（未识别到目录） */
    private Boolean singlePage;

    private Integer chapterCount;

    private List<ChapterItemVO> chapters = new ArrayList<>();

    private List<String> warnings = new ArrayList<>();

    @Data
    public static class ChapterItemVO {

        /** 从 1 开始的章节序号 */
        private Integer index;

        private String title;

        private String url;
    }
}
