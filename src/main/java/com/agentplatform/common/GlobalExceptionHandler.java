package com.agentplatform.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理：把异常统一翻译成 HTTP 状态码 + {@link Result} 文案。
 *
 * <p>状态码约定：
 * <ul>
 *   <li>400 参数校验失败；401 未指明用户；404 资源不存在；409 状态冲突（待确认、重名）；
 *       413 文件过大；500 未预期异常；</li>
 *   <li>业务异常一律带语义化 errorCode，前端据此分支。</li>
 * </ul>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<Result<Void>> handleBiz(BizException ex) {
        BizErrorCode code = ex.getErrorCode();
        log.info("业务异常 code={} msg={}", code.code(), ex.getMessage());
        return ResponseEntity.status(toHttpStatus(code)).body(Result.fail(code, ex.getMessage()));
    }

    /** 参数校验失败（@Valid / @Validated） */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Void>> handleInvalid(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(e -> e.getField() + " " + e.getDefaultMessage())
                .orElse("请求参数不合法");
        return ResponseEntity.badRequest().body(Result.fail(BizErrorCode.INVALID_REQUEST, detail));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Result<Void>> handleTooLarge(MaxUploadSizeExceededException ex) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Result.fail(BizErrorCode.ATTACHMENT_TOO_LARGE));
    }

    /**
     * 静态资源/未知路径。
     *
     * <p>这类请求在公网扫描下会持续出现（{@code /favicon.ico}、{@code /.env}、各类探测路径），
     * 属于「地址不存在」而不是「服务出错」，所以只留一行 debug，不打堆栈——
     * 否则真正的异常会被噪声淹没。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNoResource(NoResourceFoundException ex) {
        log.debug("静态资源不存在：{}", ex.getResourcePath());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Result.fail(BizErrorCode.RESOURCE_NOT_FOUND, "请求的地址不存在"));
    }

    /**
     * 请求方法用错（比如对只支持 GET 的路径发 POST）。
     *
     * <p>和下面两个处理器同一类问题：<b>调用姿势不对，不是服务端出错</b>。
     * 默认会掉进 {@link #handleOther} 记 ERROR + 整段堆栈，把真故障淹掉，
     * 所以单独接住，翻译成 4xx 并只留一行 warn。
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleBadMethod(HttpRequestMethodNotSupportedException ex) {
        log.warn("请求方法不支持：{}（支持 {}）", ex.getMethod(), ex.getSupportedHttpMethods());
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(Result.fail(BizErrorCode.INVALID_REQUEST, "请求方法 " + ex.getMethod() + " 不被该接口支持"));
    }

    /** 请求体类型不对（该发 JSON 的发了 multipart，或反过来） */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleBadMediaType(HttpMediaTypeNotSupportedException ex) {
        log.warn("请求 Content-Type 不支持：{}", ex.getContentType());
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
                .body(Result.fail(BizErrorCode.INVALID_REQUEST, "请求体类型不被支持，请改用 application/json 或 multipart/form-data"));
    }

    /** 请求体读不成对象（JSON 语法错误、字段类型对不上） */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleUnreadable(HttpMessageNotReadableException ex) {
        log.warn("请求体解析失败：{}", ex.getMostSpecificCause().getMessage());
        return ResponseEntity.badRequest()
                .body(Result.fail(BizErrorCode.INVALID_REQUEST, "请求体格式不正确，无法解析"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleOther(Exception ex) {
        log.error("未预期异常", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.fail(BizErrorCode.INTERNAL_ERROR, ex.getMessage()));
    }

    /** 错误码到 HTTP 状态码的映射，让 curl / 网关也能按状态码判断 */
    private static HttpStatus toHttpStatus(BizErrorCode code) {
        return switch (code) {
            case USER_NOT_SPECIFIED, USER_NOT_FOUND -> HttpStatus.UNAUTHORIZED;
            case SESSION_NOT_FOUND, SKILL_NOT_FOUND, ATTACHMENT_NOT_FOUND, RESOURCE_NOT_FOUND ->
                    HttpStatus.NOT_FOUND;
            case PENDING_CONFIRMATION_REQUIRED, CONFIRMATION_NOT_MATCHED, SKILL_NAME_CONFLICT,
                    SKILL_NOT_EDITABLE -> HttpStatus.CONFLICT;
            case ATTACHMENT_TOO_LARGE, ATTACHMENT_TOTAL_TOO_LARGE -> HttpStatus.PAYLOAD_TOO_LARGE;
            case ATTACHMENT_COUNT_EXCEEDED -> HttpStatus.BAD_REQUEST;
            case ATTACHMENT_FORMAT_UNSUPPORTED -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case SKILL_NAME_INVALID, INVALID_REQUEST, SKILL_FORMAT_UNSUPPORTED -> HttpStatus.BAD_REQUEST;
            case INTERNAL_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }
}
