package com.shownacos.common.exception;

import com.shownacos.common.result.ResultCode;
import lombok.Getter;

/**
 * 可预期的业务异常。由 GlobalExceptionHandler 统一转换为 {@link com.shownacos.common.result.Result}。
 */
@Getter
public class BusinessException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int code;

    public BusinessException(ResultCode resultCode) {
        super(resultCode.getMessage());
        this.code = resultCode.getCode();
    }

    public BusinessException(ResultCode resultCode, String message) {
        super(message);
        this.code = resultCode.getCode();
    }

    public BusinessException(int code, String message) {
        super(message);
        this.code = code;
    }
}
