package com.shownacos.monitor.controller;

import com.shownacos.common.result.Result;
import com.shownacos.monitor.service.NacosMonitorService;
import com.shownacos.monitor.vo.NacosMonitorOverviewVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Nacos 微服务监控")
@RestController
@RequestMapping("/api/monitor")
@RequiredArgsConstructor
public class NacosMonitorController {

    private final NacosMonitorService nacosMonitorService;

    @Operation(summary = "微服务运行状态总览",
            description = "实时读取 Nacos 服务列表与实例列表，聚合实例数、健康数与 UP/DOWN 状态")
    @GetMapping("/services")
    public Result<NacosMonitorOverviewVO> services() {
        return Result.success(nacosMonitorService.overview());
    }
}
