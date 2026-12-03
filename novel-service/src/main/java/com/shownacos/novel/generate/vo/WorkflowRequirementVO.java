package com.shownacos.novel.generate.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 工作流的输入需求：前端选中工作流后按这里的字段渲染表单、做必填校验。
 * <p>
 * 字段全部来自工作流转换后的接口格式图，所以「工作流里没有的东西」前端也不会再显示，
 * 不会再出现「工作流固定 1024×768，界面却在调尺寸」这种无效操作。
 * </p>
 */
@Data
public class WorkflowRequirementVO {

    private String id;

    private String name;

    /** 产物类型：image / video */
    private String kind;

    /** 需要用户提供一张输入图片 */
    private boolean needsImage;

    /** 可注入 / 必需的输入项，按界面展示顺序排列 */
    private List<Field> fields = new ArrayList<>();

    /** 提示信息，不影响提交 */
    private List<String> notes = new ArrayList<>();

    /** 本机缺失的模型，非空时前端应禁止提交 */
    private List<String> missingModels = new ArrayList<>();

    @Data
    public static class Field {

        /** image / text / negative / width / height / seed / steps / cfg / denoise / frames / fps */
        private String key;

        private String label;

        /** image / text / int / float / seed */
        private String type;

        private boolean required;

        /** 对应工作流里的节点 id 与输入名，便于排查 */
        private String node;

        private String field;

        /** 工作流里当前的值，前端用作默认值 */
        private Object defaultValue;

        private Double min;

        private Double max;

        private Double step;
    }
}
