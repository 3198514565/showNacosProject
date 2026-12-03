package com.shownacos.monitor.exception;

/**
 * Nacos 不可达、鉴权失败或响应异常时抛出，由监控服务统一降级处理。
 */
public class NacosUnavailableException extends RuntimeException {

    public NacosUnavailableException(String message) {
        super(message);
    }

    public NacosUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
