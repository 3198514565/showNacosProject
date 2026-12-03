package com.shownacos.monitor.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单个服务实例的展示信息。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ServiceInstanceVO {

    private String instanceId;

    private String ip;

    private int port;

    /** 心跳健康检查结果 */
    private boolean healthy;

    /** 是否在 Nacos 中被启用 */
    private boolean enabled;

    private String clusterName;

    private double weight;
}
