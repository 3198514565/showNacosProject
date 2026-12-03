package com.shownacos.novel.media.vo;

import lombok.Data;

/**
 * 授权漫画靶场列表页中的单个作品条目。
 */
@Data
public class ComicLabListingItemVO {

    private Long workId;

    private String title;

    private String cover;

    private Integer chapterCount;

    /** 由列表页推导出的作品详情页地址，供前端回填后继续解析 */
    private String pageUrl;
}
