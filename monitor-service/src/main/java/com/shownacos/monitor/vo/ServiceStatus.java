package com.shownacos.monitor.vo;

/**
 * 服务健康状态：UP = 至少一个健康且启用的实例；DOWN = 有实例但全部不可用；
 * UNKNOWN = 查询实例失败。
 */
public enum ServiceStatus {
    UP,
    DOWN,
    UNKNOWN
}
