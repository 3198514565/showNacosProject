package com.shownacos.novel.media.vo;

import lombok.Data;

/**
 * 站点登录会话（对外展示用）：只回显 Cookie 摘要，不把完整 Cookie 发给前端。
 */
@Data
public class MediaSessionVO {

    /** 会话所属域名 */
    private String host;

    /** Cookie 摘要，例如 PHPSESSID=abc123...（3 项） */
    private String cookiePreview;

    /** Cookie 条目数 */
    private int cookieCount;

    /** 是否使用自定义 UA（登录态常与 UA 绑定） */
    private boolean customUserAgent;

    /** 备注，例如「账号登录：demo」 */
    private String note;

    /** 更新时间，yyyy-MM-dd HH:mm */
    private String updatedAt;
}
