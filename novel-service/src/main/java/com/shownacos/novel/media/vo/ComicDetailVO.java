package com.shownacos.novel.media.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 漫画作品详情：封面与章节列表，用于从目录进入具体漫画后选择章节阅读。
 */
@Data
public class ComicDetailVO {

    private String title;

    private String pageUrl;

    private String cover;

    private Integer chapterCount;

    private List<Chapter> chapters = new ArrayList<>();

    private List<String> warnings = new ArrayList<>();

    @Data
    public static class Chapter {

        private String title;

        private String url;
    }
}
