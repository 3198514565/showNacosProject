package com.shownacos.novel.media.vo;

import lombok.Data;

/**
 * 站点登录 / 登录态校验结果。
 */
@Data
public class MediaSessionLoginVO {

    /** 是否成功拿到可用登录态 */
    private boolean success;

    /** 结果说明，直接展示给用户 */
    private String message;

    /** 会话所属域名 */
    private String host;

    /** 登录后最终跳转到的地址 */
    private String finalUrl;

    /** 拿到的 Cookie 条目数 */
    private int cookieCount;

    /** 是否验证过登录态（未验证时为 null） */
    private Boolean verified;

    /** 验证结论 */
    private String verifyMessage;

    /** 验证页面的标题 */
    private String pageTitle;
}
