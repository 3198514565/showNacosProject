package com.shownacos.novel.media.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 校验当前登录态是否仍然有效。
 */
@Data
public class MediaSessionVerifyRequest {

    /** 需要登录才能看的页面地址 */
    @NotBlank(message = "请填写要验证的页面地址")
    private String url;
}
