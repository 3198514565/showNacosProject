package com.shownacos.novel.vo;

import lombok.Data;

import java.util.List;

/**
 * 异步导入任务状态。
 */
@Data
public class ImportTaskVO {

    private String taskId;

    /** RUNNING / SUCCESS / FAILED */
    private String status;

    private String title;

    private Integer total;

    private Integer finished;

    private Integer success;

    private Integer failed;

    private Long novelId;

    private String message;

    /** 失败的章节及原因（最多返回若干条） */
    private List<String> errors;
}
