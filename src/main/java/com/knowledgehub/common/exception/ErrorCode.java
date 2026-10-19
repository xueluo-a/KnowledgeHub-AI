package com.knowledgehub.common.exception;

import org.springframework.http.HttpStatus;

public enum ErrorCode {

    VALIDATION_ERROR(
            "VALIDATION_ERROR",
            "请求参数校验失败",
            HttpStatus.BAD_REQUEST
    ),
    BAD_REQUEST(
            "BAD_REQUEST",
            "请求格式不正确",
            HttpStatus.BAD_REQUEST
    ),
    UNAUTHORIZED(
            "UNAUTHORIZED",
            "未认证或认证已失效",
            HttpStatus.UNAUTHORIZED
    ),
    FORBIDDEN(
            "FORBIDDEN",
            "没有执行该操作的权限",
            HttpStatus.FORBIDDEN
    ),
    RESOURCE_NOT_FOUND(
            "RESOURCE_NOT_FOUND",
            "请求的资源不存在",
            HttpStatus.NOT_FOUND
    ),
    CONFLICT(
            "CONFLICT",
            "请求与当前资源状态冲突",
            HttpStatus.CONFLICT
    ),
    INTERNAL_ERROR(
            "INTERNAL_ERROR",
            "服务器内部错误",
            HttpStatus.INTERNAL_SERVER_ERROR
    );

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;

    ErrorCode(
            String code,
            String message,
            HttpStatus httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }
}