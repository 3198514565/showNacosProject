package com.shownacos.monitor.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Nacos OpenAPI：GET /nacos/v1/ns/instance/list 的响应。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class NacosInstanceListDTO {

    private String name;

    private String groupName;

    private List<Host> hosts = new ArrayList<>();

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Host {

        private String instanceId;

        private String ip;

        private int port;

        /** 心跳/健康检查是否通过 */
        private boolean healthy;

        /** 是否在控制台被手动下线 */
        private boolean enabled;

        private boolean ephemeral;

        private double weight;

        private String clusterName;

        private Map<String, String> metadata;
    }
}
