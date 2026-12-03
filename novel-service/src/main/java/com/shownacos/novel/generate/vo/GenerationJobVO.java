package com.shownacos.novel.generate.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 生成任务：一次粘贴的长文本会被切成多个子任务逐段生成。
 */
@Data
public class GenerationJobVO {

    private String id;

    /** image | video */
    private String mode;

    /** 实际使用的工作流名称；内置流程时标明 */
    private String workflow;

    /** running | queued | done | partial | failed | cancelled */
    private String status = "queued";

    private int total;

    private int completed;

    private int failed;

    /**
     * 排队位置：0 表示正在生成 / 无需排队；大于 0 表示前面还有几个任务。
     * 前端据此显示「排队中（前面还有 N 个）」。
     */
    private int queuePosition;

    /** 提交时选择的工作流 id；内置流程为空，用于「再来一张」 */
    private String workflowId;

    private String message;

    private long createdAt = System.currentTimeMillis();

    /** 结束时间（完成 / 失败 / 取消），0 表示还没结束 */
    private long finishedAt;

    private List<GenerationItemVO> items = new ArrayList<>();
}
