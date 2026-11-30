package com.agentplatform.common;

import java.util.Map;

/**
 * 统一响应包装。
 *
 * <p>所有非流式接口都返回这个结构，前端只需判断 {@code success}；
 * {@code errorCode} 是给前端做分支的语义化错误码，见 {@link BizErrorCode}。
 *
 * @param success   是否成功
 * @param errorCode 失败时的错误码，成功时为 null
 * @param message   给用户看的文案
 * @param data      业务数据，失败时为 null
 */
public record Result<T>(boolean success, String errorCode, String message, T data) {

    public static <T> Result<T> ok(T data) {
        return new Result<>(true, null, "ok", data);
    }

    public static <T> Result<T> ok() {
        return new Result<>(true, null, "ok", null);
    }

    public static <T> Result<T> fail(BizErrorCode errorCode, String message) {
        return new Result<>(false, errorCode.code(), message == null ? errorCode.defaultMessage() : message, null);
    }

    public static <T> Result<T> fail(BizErrorCode errorCode) {
        return fail(errorCode, null);
    }

    /** 失败时也把上下文数据带回去（例如 409 时把待确认操作列表塞给前端渲染） */
    public static <T> Result<T> failWith(BizErrorCode errorCode, String message, T data) {
        return new Result<>(false, errorCode.code(), message == null ? errorCode.defaultMessage() : message, data);
    }

    /** 是否可重试，前端据此决定按钮文案 */
    public boolean retryable() {
        if (errorCode == null) {
            return false;
        }
        try {
            return BizErrorCode.valueOf(errorCode).retryable();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** 附加扩展信息位，预留给后续字段，避免破坏已有契约 */
    public Map<String, Object> extras() {
        return Map.of();
    }
}
