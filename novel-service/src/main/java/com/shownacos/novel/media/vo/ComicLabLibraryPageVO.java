package com.shownacos.novel.media.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 已下载漫画分页目录，每本作品只出现一个摘要条目。
 */
@Data
public class ComicLabLibraryPageVO {

    private Integer page;

    private Integer size;

    private Integer total;

    private Integer totalPages;

    private List<BookSummary> books = new ArrayList<>();

    @Data
    public static class BookSummary {

        private String targetId;

        private Long workId;

        private String title;

        private Integer chapterCount;

        private Integer imageCount;

        private Long updatedAt;

        private Boolean hasVideo;

        /** 含纯文本章节（小说），前端据此调整计数文案 */
        private Boolean hasText;

        private String coverUrl;
    }
}
