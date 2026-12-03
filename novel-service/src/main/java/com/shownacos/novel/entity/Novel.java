package com.shownacos.novel.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 小说元数据。正文按章节存放在 t_novel_chapter。
 */
@Data
@TableName("t_novel")
public class Novel {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String title;

    private String author;

    private String coverUrl;

    /** 抓取来源（目录页地址），同一来源重复导入时覆盖更新 */
    private String sourceUrl;

    private String intro;

    private Integer chapterCount;

    private Integer wordCount;

    /** 0-正常 1-导入中 2-导入失败 */
    private Integer status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
