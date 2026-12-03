package com.shownacos.novel.media.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.Map;

/**
 * 账号登录请求：服务端提交站点登录表单，拿到 Cookie 后保存为会话。
 */
@Data
public class MediaSessionLoginRequest {

    /** 登录页地址，例如 https://www.example.com/login */
    @NotBlank(message = "请填写登录页地址")
    private String loginUrl;

    /** 账号 */
    @NotBlank(message = "请填写账号")
    private String username;

    /** 密码 */
    @NotBlank(message = "请填写密码")
    private String password;

    /** 可选：账号输入框的 name，留空则自动从登录表单识别 */
    private String usernameField;

    /** 可选：密码输入框的 name，留空则自动识别 */
    private String passwordField;

    /** 可选：登录成功后用来验证登录态的页面地址，一般填作品页 */
    private String verifyUrl;

    /** 可选：登录表单需要额外参数时使用（验证码、记住登录等） */
    private Map<String, String> extraFields;
}
