package com.shownacos.novel.media.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 手动保存站点登录会话：适用于站点使用前端 JS 登录、无法用账号密码自动登录的情况。
 */
@Data
public class MediaSessionSaveRequest {

    /** 站点地址或域名，例如 https://www.example.com 或 www.example.com */
    @NotBlank(message = "请填写站点地址或域名")
    private String host;

    /** 从浏览器复制来的 Cookie，形如 sessionid=xxx; token=yyy */
    @NotBlank(message = "请粘贴登录后的 Cookie")
    private String cookie;

    /** 可选：与 Cookie 配套的 User-Agent，部分站点会把登录态与 UA 绑定 */
    private String userAgent;

    /** 可选备注 */
    private String note;
}
