package com.shownacos.novel.media.vo;

import lombok.Data;

/**
 * 角色：预设角色由后端内置，自定义角色由前端保存、后端落盘。
 * <p>
 * 之前自定义角色只写在浏览器 localStorage 里，一旦浏览器清缓存、换浏览器或本地存储超限，
 * 刷新页面角色就“消失”了。现在统一存到服务端，刷新 / 换设备都能拿到。
 */
@Data
public class CharacterVO {
    private String id; // 唯一标识

    private String name; // 角色名

    private String avatar; // 头像图片 URL 或 base64

    private String description; // 外貌设定（核心！比如：1.8m 男性，黑色碎发，穿着皮夹克...）

    /** 专属负向词，生成时拼进该角色的负面提示词 */
    private String negativeDescription;

    /** 性别：male / female / 空字符串，用于补 1boy / 1girl 锚点 */
    private String gender;

    /** 是否为自定义角色：true 才允许前端编辑 / 删除 */
    private Boolean custom;
}
