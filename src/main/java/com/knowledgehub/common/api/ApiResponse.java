package com.knowledgehub.common.api;

import com.knowledgehub.common.web.RequestContext;
import lombok.Data;


public class ApiResponse<T> {

    private String code;
    private String message;
    private T data;
    private String requestId;

    public ApiResponse(String code, String message, T data, String requestId) {
        this.code = code;
        this.message = message;
        this.data = data;
        this.requestId = requestId;
    }

    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>("OK", "success", data, RequestContext.getRequestId());
    }

    public static ApiResponse<Void> success() {
        return new ApiResponse<>("OK", "success", null, RequestContext.getRequestId());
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
