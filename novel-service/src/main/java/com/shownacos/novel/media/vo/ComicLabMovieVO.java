package com.shownacos.novel.media.vo;

import lombok.Data;

/**
 * 授权靶场的视频作品信息。playlistUrl 指向完整播放列表，而非前端使用的试看列表。
 */
@Data
public class ComicLabMovieVO {

    private String targetId;

    private Long movieId;

    private String pageUrl;

    private String title;

    private String cover;

    /** 原始时长文本，如 00:21:46 */
    private String duration;

    private String playlistUrl;

    private Integer segmentCount;

    /** 播放列表总时长（秒），用于核对是否为完整版本 */
    private Double totalSeconds;
}
