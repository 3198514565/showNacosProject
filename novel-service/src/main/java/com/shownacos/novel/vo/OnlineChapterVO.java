package com.shownacos.novel.vo;

import lombok.Data;

/**
 * 在线阅读章节正文。
 */
@Data
public class OnlineChapterVO {

    /** 实际抓取的正文页地址 */
    private String url;

    /** 纯文本正文，段落以换行分隔 */
    private String content;
}
