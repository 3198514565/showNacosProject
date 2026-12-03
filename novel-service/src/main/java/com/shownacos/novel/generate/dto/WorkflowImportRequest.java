package com.shownacos.novel.generate.dto;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

/**
 * 导入工作流：把页面上传的 ComfyUI 工作流 JSON 保存到服务端。
 * <p>
 * 支持 ComfyUI 界面导出的工作流（nodes / links 结构）和 API 格式（class_type 结构），
 * 保存时保持原样，执行时再转换成 API 格式。
 */
@Data
public class WorkflowImportRequest {

    /** 展示名，默认取文件名（去掉 .json） */
    private String name;

    /** 工作流 JSON 原文 */
    private JsonNode workflow;
}
