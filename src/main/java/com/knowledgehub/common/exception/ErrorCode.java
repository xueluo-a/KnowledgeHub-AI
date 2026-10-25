package com.knowledgehub.common.exception;

import org.springframework.http.HttpStatus;

/**
 * 对外错误码：只能新增，不能修改已有条目的 code 与 HttpStatus。
 * 前端按 code 做分支，改一个字母就等于破坏契约。
 */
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
    TOKEN_EXPIRED(
            "TOKEN_EXPIRED",
            "访问令牌已过期",
            HttpStatus.UNAUTHORIZED
    ),
    TOKEN_INVALID(
            "TOKEN_INVALID",
            "访问令牌无效",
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
    /**
     * 413。单个文件或整个请求超过体积上限。
     *
     * 为什么不用 400：413 是 HTTP 里专为"载荷过大"定义的状态码，
     * 前端和 Nginx 这类中间层能直接按状态码做特殊处理（比如不再重试）。
     * 而且上传超限是部署层面的事实（multipart 上限配多少就是多少），
     * 与"参数写错了"不是一类问题。
     */
    PAYLOAD_TOO_LARGE(
            "PAYLOAD_TOO_LARGE",
            "文件超过大小限制",
            HttpStatus.PAYLOAD_TOO_LARGE
    ),
    /**
     * 415。声明的扩展名与实际内容不符，或类型不在白名单内。
     *
     * 这个码的存在意义是"让前端能区分两种失败"：
     *   415 → 换一个文件（类型不对，重试无用）
     *   400 → 改一下请求（参数缺失、文件为空等）
     * 如果统一回 400，前端只能把两种情况合并成"上传失败"，用户不知道该干什么。
     */
    UNSUPPORTED_MEDIA_TYPE(
            "UNSUPPORTED_MEDIA_TYPE",
            "不支持的文件类型",
            HttpStatus.UNSUPPORTED_MEDIA_TYPE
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
