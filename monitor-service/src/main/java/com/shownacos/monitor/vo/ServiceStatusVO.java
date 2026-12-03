package com.shownacos.monitor.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 单个微服务的运行状态。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ServiceStatusVO {

    private String name;

    private String groupName;

    /** 实例总数 */
    private int instanceCount;

    /** 健康且启用的实例数 */
    private int healthyCount;

    private ServiceStatus status;

    private List<ServiceInstanceVO> instances;
}
