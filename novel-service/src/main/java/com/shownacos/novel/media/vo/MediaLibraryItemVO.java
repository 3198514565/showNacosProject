package com.shownacos.novel.media.vo;

import lombok.Data;

import java.util.Map;

/**
 * 已下载媒体条目
 */
@Data
public class MediaLibraryItemVO {

    /** 库内文件名 */
    private String name;
    /** 文件大小（字节） */
    private long size;
    /** 最后修改时间（毫秒时间戳） */
    private long updatedAt;
    /** image / video */
    private String kind;
    /**
     * 媒体描述（即生成时的提示词）
     */
    private String description;


    /**
     * 负向提示词
     */
    private String negativeDescription;

    /**
     * 生成参数快照（seed / 尺寸 / 工作流 / 参考图等），「再来一张」据此重新提交。
     * 老数据没有旁路文件时为空。
     */
    private Map<String, Object> params;
}
