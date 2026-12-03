package com.shownacos.novel.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 小说章节，正文为纯文本（保留段落换行）。
 */
@Data
@TableName("t_novel_chapter")
public class NovelChapter {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long novelId;

    /** 章节顺序，从 1 开始 */
    private Integer chapterIndex;

    private String title;

    private String content;

    private Integer wordCount;

    private String sourceUrl;

    private LocalDateTime createTime;
}
