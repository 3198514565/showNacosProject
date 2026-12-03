package com.shownacos.common.result;

import lombok.Getter;

/**
 * 统一业务响应码。
 * 约定：0 表示成功，4xxx 表示业务可预期失败（HTTP 状态码仍为 200），5xx 表示系统异常。
 */
@Getter
public enum ResultCode {

    SUCCESS(0, "成功"),
    PARAM_ERROR(400, "参数错误"),
    NOT_FOUND(404, "数据不存在"),
    DUPLICATE_REQUEST(409, "请求已处理，请勿重复提交"),

    STOCK_NOT_ENOUGH(4001, "库存不足"),
    ACCOUNT_NOT_ENOUGH(4002, "账户余额不足"),
    LOCK_BUSY(4003, "系统繁忙，请稍后重试"),
    REMOTE_ERROR(4004, "下游服务调用失败"),

    SYSTEM_ERROR(500, "系统异常");

    private final int code;
    private final String message;

    ResultCode(int code, String message) {
        this.code = code;
        this.message = message;
    }
}
