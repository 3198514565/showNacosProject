package com.shownacos.novel.media.vo;

import lombok.Data;

/**
 * 视频就绪信息：前端拿到后直接打开漫画库阅读器在线播放。
 */
@Data
public class ComicLabMoviePlayVO {

    private String targetId;

    private Long workId;

    private String title;

    /** 是否本次请求触发了完整下载 */
    private Boolean downloaded;
}
