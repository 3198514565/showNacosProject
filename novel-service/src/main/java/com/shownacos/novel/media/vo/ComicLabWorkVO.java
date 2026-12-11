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

    /** 作品类型：comic 漫画、book 小说，前端据此调整文案 */
    private String workType;

    private List<Chapter> chapters = new ArrayList<>();

    /** 命中列表页/首页时返回作品清单，此时 workId 为 0、chapters 为空 */
    private List<ComicLabListingItemVO> listing;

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
