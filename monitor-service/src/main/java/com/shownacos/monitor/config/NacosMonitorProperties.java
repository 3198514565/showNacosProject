package com.shownacos.monitor.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Nacos OpenAPI 访问配置。
 * namespace 留空表示 public 命名空间；username/password 仅在 Nacos 开启鉴权时填写。
 */
@Data
@ConfigurationProperties(prefix = "nacos.monitor")
public class NacosMonitorProperties {

    /** Nacos 地址，支持 127.0.0.1:8848 或 http://nacos.example.com:8848 */
    private String serverAddr = "127.0.0.1:8848";

    /** 命名空间 ID，空字符串代表 public */
    private String namespace = "";

    /** 服务分组 */
    private String group = "DEFAULT_GROUP";

    /** 开启鉴权时填写 */
    private String username = "";

    /** 开启鉴权时填写 */
    private String password = "";

    private Duration connectTimeout = Duration.ofSeconds(3);

    private Duration readTimeout = Duration.ofSeconds(5);

    /** 服务列表与实例列表的分页大小 */
    private int pageSize = 100;
}
