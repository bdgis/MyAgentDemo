package com.agentplatform.common;

/**
 * 业务异常：凡是「前端能理解、需要给文案」的失败都抛这个，由 {@link GlobalExceptionHandler} 统一转成 Result。
 */
public class BizException extends RuntimeException {

    private final BizErrorCode errorCode;

    public BizException(BizErrorCode errorCode) {
        this(errorCode, errorCode.defaultMessage());
    }

    public BizException(BizErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public BizErrorCode getErrorCode() {
        return errorCode;
    }
}
