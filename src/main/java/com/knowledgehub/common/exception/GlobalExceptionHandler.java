package com.knowledgehub.common.exception;

import com.knowledgehub.common.api.ApiResponse;
import com.knowledgehub.common.api.FieldViolation;
import com.knowledgehub.common.web.RequestContext;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log =
            LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusinessException(
            BusinessException exception) {
        ErrorCode errorCode = exception.getErrorCode();

        log.warn("Business exception: code={}", errorCode.getCode());

        return ResponseEntity
                .status(errorCode.getHttpStatus())
                .body(ApiResponse.error(
                        errorCode.getCode(),
                        errorCode.getMessage(),
                        RequestContext.getRequestId()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<List<FieldViolation>>>
    handleMethodArgumentNotValid(
            MethodArgumentNotValidException exception) {

        List<FieldViolation> violations =
                exception.getBindingResult()
                        .getFieldErrors()
                        .stream()
                        .map(this::toViolation)
                        .toList();

        return ResponseEntity.badRequest()
                .body(new ApiResponse<>(
                        ErrorCode.VALIDATION_ERROR.getCode(),
                        ErrorCode.VALIDATION_ERROR.getMessage(),
                        violations,
                        RequestContext.getRequestId()));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>>
    handleConstraintViolation(
            ConstraintViolationException exception) {

        return ResponseEntity.badRequest()
                .body(ApiResponse.error(
                        ErrorCode.VALIDATION_ERROR.getCode(),
                        ErrorCode.VALIDATION_ERROR.getMessage(),
                        RequestContext.getRequestId()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>>
    handleUnreadableMessage(
            HttpMessageNotReadableException exception) {

        return ResponseEntity.badRequest()
                .body(ApiResponse.error(
                        ErrorCode.BAD_REQUEST.getCode(),
                        ErrorCode.BAD_REQUEST.getMessage(),
                        RequestContext.getRequestId()));
    }

    /**
     * 方法级权限（@PreAuthorize）不通过时，Spring Security 抛 AccessDeniedException。
     * 它穿过 DispatcherServlet 时会被 @RestControllerAdvice 捕获——如果不显式接管，
     * 就会落到下面的兜底分支，403 被误报成 500。这是接入 Security 后必踩的一脚。
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(
            AccessDeniedException exception) {

        log.warn("Access denied: {}", exception.getMessage());

        return ResponseEntity
                .status(ErrorCode.FORBIDDEN.getHttpStatus())
                .body(ApiResponse.error(
                        ErrorCode.FORBIDDEN.getCode(),
                        ErrorCode.FORBIDDEN.getMessage(),
                        RequestContext.getRequestId()));
    }

    /**
     * Spring 6.1 起，静态资源找不到抛 NoResourceFoundException（而不是返回 404 页面）。
     * 不接管的话同样会落进兜底分支，把"路径写错了"报成 500，掩盖真实问题。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResourceFound(
            NoResourceFoundException exception) {

        return ResponseEntity
                .status(ErrorCode.RESOURCE_NOT_FOUND.getHttpStatus())
                .body(ApiResponse.error(
                        ErrorCode.RESOURCE_NOT_FOUND.getCode(),
                        ErrorCode.RESOURCE_NOT_FOUND.getMessage(),
                        RequestContext.getRequestId()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>>
    handleUnexpectedException(Exception exception) {

        log.error("Unexpected server exception, requestId={}",
                RequestContext.getRequestId(), exception);

        return ResponseEntity.internalServerError()
                .body(ApiResponse.error(
                        ErrorCode.INTERNAL_ERROR.getCode(),
                        ErrorCode.INTERNAL_ERROR.getMessage(),
                        RequestContext.getRequestId()));
    }

    private FieldViolation toViolation(FieldError fieldError) {
        return new FieldViolation(
                fieldError.getField(),
                fieldError.getDefaultMessage() == null
                        ? "参数不合法"
                        : fieldError.getDefaultMessage());
    }
}
