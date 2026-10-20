package com.knowledgehub.common.exception;

import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.api.FieldViolation;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 直接 new handler 调用，不启动 Spring 容器：异常映射是纯逻辑，
 * 单元测试就要快。容器级的端到端断言等第 3 周有了 Controller 再用 MockMvc 补。
 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void businessException_shouldMapToErrorCodeStatusAndBody() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleBusinessException(
                        new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals("RESOURCE_NOT_FOUND", response.getBody().getCode());
    }

    @Test
    void validationException_shouldCollectFieldViolations() throws Exception {
        BeanPropertyBindingResult bindingResult =
                new BeanPropertyBindingResult(new Object(), "createUserRequest");
        bindingResult.addError(
                new FieldError("createUserRequest", "email", "不能为空"));

        Method method =
                GlobalExceptionHandlerTest.class.getDeclaredMethod("dummy", String.class);
        MethodArgumentNotValidException exception =
                new MethodArgumentNotValidException(
                        new MethodParameter(method, 0), bindingResult);

        ResponseEntity<ApiResponse<List<FieldViolation>>> response =
                handler.handleMethodArgumentNotValid(exception);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("VALIDATION_ERROR", response.getBody().getCode());
        List<FieldViolation> violations = response.getBody().getData();
        assertEquals(1, violations.size());
        assertEquals("email", violations.get(0).field());
        assertEquals("不能为空", violations.get(0).reason());
    }

//    @Test
//    void typeMismatch_shouldBeBadRequestNotServerError() {
//        // 构造器签名：(值, 期望类型, 参数名, MethodParameter, cause)
//        MethodArgumentTypeMismatchException exception =
//                new MethodArgumentTypeMismatchException(
//                        "abc", Long.class, "id", null, null);
//
//        ResponseEntity<ApiResponse<Void>> response =
//                handler.handleTypeMismatch(exception);
//
//        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
//        assertEquals("BAD_REQUEST", response.getBody().getCode());
//    }

    @Test
    void unexpectedException_shouldNotLeakInternalDetails() {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleUnexpectedException(new IllegalStateException(
                        "connect to db@10.0.0.9:3306 failed, password=abc123"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("INTERNAL_ERROR", response.getBody().getCode());
        // 内部细节（含密码）只进日志，绝不进响应体
        assertFalse(response.getBody().getMessage().contains("abc123"));
    }

    // 仅用于给 MethodArgumentNotValidException 提供一个真实的参数位置
    private void dummy(String email) {
    }
}
