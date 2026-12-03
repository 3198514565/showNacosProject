package com.shownacos.monitor.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;

/**
 * 微服务运行状态总览，作为前端监控区的数据源。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class NacosMonitorOverviewVO {

    /** Nacos 是否可访问；false 时 services 为空并通过 message 说明原因 */
    private boolean available;

    private String message;

    private String namespace;

    private String group;

    private int totalServices;

    private int upServices;

    private int downServices;

    private Instant updatedAt;

    private List<ServiceStatusVO> services;
}
