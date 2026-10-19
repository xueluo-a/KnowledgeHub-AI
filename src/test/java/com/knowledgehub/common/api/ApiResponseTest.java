package com.knowledgehub.common.api;

import com.knowledgehub.common.exception.ErrorCode;
import com.knowledgehub.common.web.RequestContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ApiResponseTest {

    @AfterEach
    void tearDown() {
        RequestContext.clear();
    }

    @Test
    void success_shouldCarryDataAndRequestId() {
        RequestContext.setRequestId("req-001");

        ApiResponse<String> response = ApiResponse.success("hello");

        assertEquals("SUCCESS", response.getCode());
        assertEquals("hello", response.getData());
        assertEquals("req-001", response.getRequestId());
    }

    @Test
    void success_withoutData_shouldHaveNullData() {
        ApiResponse<Void> response = ApiResponse.success();

        assertEquals("SUCCESS", response.getCode());
        assertNull(response.getData());
    }

    @Test
    void error_shouldUseGivenCodeAndMessage() {
        ApiResponse<Void> response = ApiResponse.error(
                ErrorCode.RESOURCE_NOT_FOUND.getCode(),
                ErrorCode.RESOURCE_NOT_FOUND.getMessage(),
                "req-002");

        assertEquals("RESOURCE_NOT_FOUND", response.getCode());
        assertEquals("请求的资源不存在", response.getMessage());
        assertEquals("req-002", response.getRequestId());
        assertNull(response.getData());
    }

    @Test
    void nullRequestId_shouldBeNormalizedToEmptyString() {
        ApiResponse<Void> response = new ApiResponse<>("X", "x", null, null);

        assertEquals("", response.getRequestId());
    }
}
