package com.knowledgehub.common.web;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class RequestContextTest {

    @AfterEach
    void tearDown() {
        RequestContext.clear();
    }

    @Test
    void setGetClear() {
        // MDC 无值时返回 null；归一化成空串是 ApiResponse 的责任，这里保持原样
        assertNull(RequestContext.getRequestId());

        RequestContext.setRequestId("req-100");
        assertEquals("req-100", RequestContext.getRequestId());

        RequestContext.clear();
        assertNull(RequestContext.getRequestId());
    }
}
