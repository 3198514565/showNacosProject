package com.shownacos.monitor.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/**
 * Nacos 鉴权登录响应：POST /nacos/v1/auth/login。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class NacosLoginDTO {

    private String accessToken;

    /** 令牌有效期（秒） */
    private long tokenTtl;
}
