package com.shownacos.novel.media.vo;

import lombok.Data;

import java.util.List;

/**
 * 授权漫画靶场白名单配置。
 */
@Data
public class ComicLabTargetVO {

    private String id;

    private String name;

    private String sampleUrl;

    private String pageHost;

    private String pagePath;

    /** 同一靶场允许的详情页路径，pagePath 保留为主示例路径。 */
    private List<String> pagePaths;

    private String apiBase;

    private List<String> imageHosts;

    private Boolean builtIn;

    private Long createdAt;
}
