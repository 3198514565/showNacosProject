package com.shownacos.novel.media.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 漫画库中的一本作品，章节与图片列表顺序即在线阅读顺序。
 */
@Data
public class ComicLabBookVO {

    private String targetId;

    private Long workId;

    private String title;

    private String pageUrl;

    private Long updatedAt;

    private Integer chapterCount;

    private Integer imageCount;

    private List<Chapter> chapters = new ArrayList<>();

    @Data
    public static class Chapter {

        private Long id;

        private String title;

        private Integer sort;

        private Integer type;

        private Integer price;

        private Boolean vip;

        private Integer imageCount;

        private List<String> images = new ArrayList<>();
    }
}
