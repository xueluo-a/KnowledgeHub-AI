package com.knowledgehub.common.web;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void shouldGenerateRequestId_andWriteToMdcHeaderAndContext() throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/ping");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> seenInsideChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> {
            seenInsideChain.set(MDC.get(RequestContext.REQUEST_ID));
            assertNotNull(RequestContext.getRequestId());
        });

        // 链路内：MDC 与 RequestContext 有值，日志 pattern 才能取到
        assertNotNull(seenInsideChain.get());
        // UUID 标准形态 36 字符（含连字符）
        assertEquals(36, seenInsideChain.get().length());
        // 响应头带回 requestId，客户端报障时能引用
        assertEquals(seenInsideChain.get(),
                response.getHeader(RequestIdFilter.HEADER_NAME));
        // 链路结束后：MDC 必须清掉。Tomcat 线程是池化复用的，
        // 不清理会把上一个请求的 ID 泄漏给下一个请求
        assertNull(MDC.get(RequestContext.REQUEST_ID));
        assertNull(RequestContext.getRequestId());
    }

    @Test
    void shouldAlwaysGenerateServerSide_evenIfClientSendsHeader() throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("GET", "/api/v1/ping");
        request.addHeader(RequestIdFilter.HEADER_NAME, "forged-by-client-001");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
        });

        // 不信任客户端传入的 ID：可伪造、可携带特殊字符污染日志
        assertNotEquals("forged-by-client-001",
                response.getHeader(RequestIdFilter.HEADER_NAME));
        assertEquals(36,
                response.getHeader(RequestIdFilter.HEADER_NAME).length());
    }
}
