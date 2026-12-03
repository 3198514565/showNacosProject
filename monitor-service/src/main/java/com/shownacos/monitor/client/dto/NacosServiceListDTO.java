package com.shownacos.monitor.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * Nacos OpenAPI：GET /nacos/v1/ns/service/list 的响应。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class NacosServiceListDTO {

    /** 命名空间内的服务总数 */
    private int count;

    /** 当前页的服务名列表 */
    private List<String> doms = new ArrayList<>();
}
