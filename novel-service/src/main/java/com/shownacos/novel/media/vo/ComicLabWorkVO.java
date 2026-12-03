package com.shownacos.novel.media.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 授权漫画靶场的作品与可选章节。
 */
@Data
public class ComicLabWorkVO {

    private String targetId;

    private Long workId;

    private String pageUrl;

    private String title;

    private Integer chapterCount;

    private Integer vipCount;

    private List<Chapter> chapters = new ArrayList<>();

    @Data
    public static class Chapter {

        private Long id;

        private String title;

        private Integer sort;

        private Integer type;

        private Integer price;

        private Boolean vip;
    }
}
