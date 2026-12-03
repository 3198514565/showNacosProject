package com.shownacos.novel.media.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 新增 / 修改自定义角色。id 为空表示新增；带 custom_ 前缀的 id 表示修改已有角色。
 */
@Data
public class CharacterSaveRequest {

    /** 新增时可不传，由后端生成 custom_ 开头的唯一 id */
    private String id;

    @NotBlank(message = "角色名称不能为空")
    private String name;

    @NotBlank(message = "角色外貌描述不能为空")
    private String description;

    /** 头像：远程地址或 base64，前端会先压缩到 320px 以内 */
    private String avatar;

    /** 专属负向词 */
    private String negativeDescription;

    /** 性别：male / female / 空 */
    private String gender;
}
