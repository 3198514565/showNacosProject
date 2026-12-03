package com.shownacos.novel.generate.vo;

import lombok.Data;

/**
 * 工作流自动推荐结果：只做默认建议，用户仍可手动改选。
 */
@Data
public class WorkflowRecommendVO {

    /** 推荐的工作流 id，没有可用工作流时为空 */
    private String workflowId;

    private String workflowName;

    /** 推荐输出类型：image / video */
    private String kind;

    /** 推荐理由，页面直接展示 */
    private String reason;
}
