package com.shownacos.monitor;

import com.shownacos.monitor.config.NacosMonitorProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 个人站点后端：不注册到 Nacos，仅作为消费者调用 Nacos OpenAPI 读取服务与实例信息。
 */
@SpringBootApplication(scanBasePackages = "com.shownacos")
@EnableConfigurationProperties(NacosMonitorProperties.class)
public class MonitorServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(MonitorServiceApplication.class, args);
    }
}
