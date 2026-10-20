package com.knowledgehub.common.api;

import com.knowledgehub.common.web.RequestContext;

/**
 * 统一响应壳：所有接口（含错误响应）都长这个样子。
 *
 * 成功码为什么要单独定义常量：
 *   它是前端唯一会硬编码判断的字符串，散落成字面量就迟早有人写成 "success" / "OK"，
 *   而这三种写法在 JSON 里不相等，前端分支会静默失效。收敛成一个常量，只有一处可改。
 *
 * requestId 为什么在构造时把 null 归一化成空串：
 *   RequestContext 基于 MDC，非 HTTP 线程（单元测试、定时任务、异步线程）拿不到值，
 *   直接返回 null 会让前端出现 `undefined`；空串至少是稳定类型，前端三处取号逻辑不用各写一次判空。
 */
public class ApiResponse<T> {

    /** 成功业务码。与 ErrorCode 里的错误码共用同一命名风格：全大写下划线。 */
    public static final String SUCCESS_CODE = "SUCCESS";

    private static final String SUCCESS_MESSAGE = "success";

    private final String code;
    private final String message;
    private final T data;
    private final String requestId;

    public ApiResponse(String code, String message, T data, String requestId) {
        this.code = code;
        this.message = message;
        this.data = data;
        this.requestId = requestId == null ? "" : requestId;
    }

    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(
                SUCCESS_CODE, SUCCESS_MESSAGE, data, RequestContext.getRequestId());
    }

    public static ApiResponse<Void> success() {
        return new ApiResponse<>(
                SUCCESS_CODE, SUCCESS_MESSAGE, null, RequestContext.getRequestId());
    }

    public static ApiResponse<Void> error(String code, String message, String requestId) {
        return new ApiResponse<>(code, message, null, requestId);
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public T getData() {
        return data;
    }

    public String getRequestId() {
        return requestId;
    }
}
