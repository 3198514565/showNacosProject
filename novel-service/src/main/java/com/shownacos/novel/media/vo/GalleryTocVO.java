package com.shownacos.novel.media.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 图片 / 漫画站点目录解析结果：一次返回目录页下的多个条目。
 */
@Data
public class GalleryTocVO {

    private String title;

    /** 目录页实际地址（跟随跳转后） */
    private String pageUrl;

    private Integer itemCount;

    private List<ItemVO> items = new ArrayList<>();

    private List<String> warnings = new ArrayList<>();

    @Data
    public static class ItemVO {

        private String title;

        private String url;

        /** 列表里的缩略图，可能为空 */
        private String cover;
    }
}
