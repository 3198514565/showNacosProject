package com.shownacos.novel.media.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 图集（漫画 / 图片）解析结果。
 */
@Data
public class GalleryPreviewVO {

    private String title;

    /** 实际解析的页面地址（跟随跳转后） */
    private String pageUrl;

    /** 当前页图片数量 */
    private Integer imageCount;

    private List<ImageItemVO> images = new ArrayList<>();

    /** 下一页地址，为空表示已经是最后一页 */
    private String nextPageUrl;

    private List<String> warnings = new ArrayList<>();

    @Data
    public static class ImageItemVO {

        private String url;

        private Integer width;

        private Integer height;

        /** 是否为页面上的懒加载图（仅用于提示） */
        private Boolean lazy;
    }
}
