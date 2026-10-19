package com.knowledgehub.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 错误码是对外契约：客户端（前端/对接方）会按 code 写分支逻辑。
 * 这个测试是「契约守门测试」——任何对 ErrorCode 的改名、改状态码都会在这里红掉，
 * 提醒你客户端正在依赖它，必须走「新增枚举值，不动旧值」的路径。
 */
class ErrorCodeTest {

    @Test
    void codesAreStable() {
        assertEquals("VALIDATION_ERROR", ErrorCode.VALIDATION_ERROR.getCode());
        assertEquals("BAD_REQUEST", ErrorCode.BAD_REQUEST.getCode());
        assertEquals("UNAUTHORIZED", ErrorCode.UNAUTHORIZED.getCode());
        assertEquals("FORBIDDEN", ErrorCode.FORBIDDEN.getCode());
        assertEquals("RESOURCE_NOT_FOUND", ErrorCode.RESOURCE_NOT_FOUND.getCode());
        assertEquals("CONFLICT", ErrorCode.CONFLICT.getCode());
        assertEquals("INTERNAL_ERROR", ErrorCode.INTERNAL_ERROR.getCode());
    }

    @Test
    void httpStatusMapping() {
        assertEquals(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR.getHttpStatus());
        assertEquals(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST.getHttpStatus());
        assertEquals(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED.getHttpStatus());
        assertEquals(HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN.getHttpStatus());
        assertEquals(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND.getHttpStatus());
        assertEquals(HttpStatus.CONFLICT, ErrorCode.CONFLICT.getHttpStatus());
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR.getHttpStatus());
    }
}
