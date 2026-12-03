package com.shownacos.novel.media.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 视频页面解析结果：返回可直接播放 / 下载的地址。
 */
@Data
public class VideoPreviewVO {

    private String title;

    /** 实际解析的页面地址（跟随跳转后） */
    private String pageUrl;

    private String poster;

    private List<VideoSourceVO> sources = new ArrayList<>();

    /** 嵌入播放器地址（无法直接提取 mp4 时给出） */
    private List<String> embeds = new ArrayList<>();

    private List<String> warnings = new ArrayList<>();

    @Data
    public static class VideoSourceVO {

        private String url;

        /** mp4 / webm / m3u8 等 */
        private String type;

        /** 是否支持直接下载（m3u8 分片需要额外合并，暂不支持） */
        private Boolean downloadable;
    }
}
