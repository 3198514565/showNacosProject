package com.shownacos.monitor.service;

import com.shownacos.monitor.client.NacosOpenApiClient;
import com.shownacos.monitor.client.dto.NacosInstanceListDTO;
import com.shownacos.monitor.config.NacosMonitorProperties;
import com.shownacos.monitor.exception.NacosUnavailableException;
import com.shownacos.monitor.vo.NacosMonitorOverviewVO;
import com.shownacos.monitor.vo.ServiceInstanceVO;
import com.shownacos.monitor.vo.ServiceStatus;
import com.shownacos.monitor.vo.ServiceStatusVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * 聚合 Nacos 服务列表与实例信息，异常时降级为空列表而不是向前端抛 500。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NacosMonitorService {

    private final NacosOpenApiClient nacosClient;
    private final NacosMonitorProperties properties;

    public NacosMonitorOverviewVO overview() {
        Instant updatedAt = Instant.now();
        try {
            List<ServiceStatusVO> services = nacosClient.listServices().stream()
                    .map(this::queryService)
                    // 异常服务排在前面，便于第一眼发现故障
                    .sorted(Comparator.comparing((ServiceStatusVO item) -> item.getStatus() == ServiceStatus.UP)
                            .thenComparing(ServiceStatusVO::getName))
                    .toList();

            int upServices = (int) services.stream()
                    .filter(item -> item.getStatus() == ServiceStatus.UP)
                    .count();

            return NacosMonitorOverviewVO.builder()
                    .available(true)
                    .namespace(properties.getNamespace())
                    .group(properties.getGroup())
                    .totalServices(services.size())
                    .upServices(upServices)
                    .downServices(services.size() - upServices)
                    .updatedAt(updatedAt)
                    .services(services)
                    .build();
        } catch (NacosUnavailableException e) {
            log.warn("Nacos 监控数据拉取失败: {}", e.getMessage());
            return NacosMonitorOverviewVO.builder()
                    .available(false)
                    .message(e.getMessage())
                    .namespace(properties.getNamespace())
                    .group(properties.getGroup())
                    .totalServices(0)
                    .upServices(0)
                    .downServices(0)
                    .updatedAt(updatedAt)
                    .services(List.of())
                    .build();
        }
    }

    private ServiceStatusVO queryService(String serviceName) {
        try {
            NacosInstanceListDTO response = nacosClient.listInstances(serviceName);
            List<NacosInstanceListDTO.Host> hosts = response.getHosts() == null
                    ? List.of()
                    : response.getHosts();

            List<ServiceInstanceVO> instances = hosts.stream()
                    .map(host -> ServiceInstanceVO.builder()
                            .instanceId(host.getInstanceId())
                            .ip(host.getIp())
                            .port(host.getPort())
                            .healthy(host.isHealthy())
                            .enabled(host.isEnabled())
                            .clusterName(host.getClusterName())
                            .weight(host.getWeight())
                            .build())
                    .toList();

            int healthyCount = (int) hosts.stream()
                    .filter(host -> host.isHealthy() && host.isEnabled())
                    .count();

            return ServiceStatusVO.builder()
                    .name(serviceName)
                    .groupName(properties.getGroup())
                    .instanceCount(instances.size())
                    .healthyCount(healthyCount)
                    .status(healthyCount > 0 ? ServiceStatus.UP : ServiceStatus.DOWN)
                    .instances(instances)
                    .build();
        } catch (NacosUnavailableException e) {
            log.warn("服务 {} 实例查询失败: {}", serviceName, e.getMessage());
            return ServiceStatusVO.builder()
                    .name(serviceName)
                    .groupName(properties.getGroup())
                    .instanceCount(0)
                    .healthyCount(0)
                    .status(ServiceStatus.UNKNOWN)
                    .instances(List.of())
                    .build();
        }
    }
}
