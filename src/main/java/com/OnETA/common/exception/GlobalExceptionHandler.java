package com.OnETA.common.exception;

import com.OnETA.common.error.ErrorCode;
import com.OnETA.common.response.ApiResponse;
import jakarta.servlet.http.HttpServletResponse;
import java.util.HashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {


    /** GlobalException 처리 */
    @ExceptionHandler(GlobalException.class)
    protected ApiResponse<Void> handleGlobalException(
            GlobalException e, HttpServletResponse response) {
        log.error("GlobalException: {}", e.getMessage(), e);
        ErrorCode errorCode = e.getErrorCode();
        response.setStatus(errorCode.getStatus().value());
        return ApiResponse.error(errorCode.getCode(), e.getMessage());
    }

    /**
     * @Valid 검증 실패 시 발생 (RequestBody)
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    protected ApiResponse<Map<String, String>> handleMethodArgumentNotValidException(
            MethodArgumentNotValidException e, HttpServletResponse response) {
        log.error("MethodArgumentNotValidException: {}", e.getMessage(), e);

        Map<String, String> errors = new HashMap<>();
        e.getBindingResult()
                .getAllErrors()
                .forEach(
                        error -> {
                            String fieldName = ((FieldError) error).getField();
                            String errorMessage = error.getDefaultMessage();
                            errors.put(fieldName, errorMessage);
                        });

        response.setStatus(ErrorCode.INVALID_INPUT_VALUE.getStatus().value());
        return ApiResponse.error(
                ErrorCode.INVALID_INPUT_VALUE.getCode(),
                ErrorCode.INVALID_INPUT_VALUE.getMessage(),
                errors);
    }

    /** 파라미터 타입 불일치 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    protected ApiResponse<Void> handleMethodArgumentTypeMismatchException(
            MethodArgumentTypeMismatchException e, HttpServletResponse response) {
        log.error("MethodArgumentTypeMismatchException: {}", e.getMessage(), e);
        response.setStatus(ErrorCode.INVALID_TYPE_VALUE.getStatus().value());
        return ApiResponse.error(
                ErrorCode.INVALID_TYPE_VALUE.getCode(), ErrorCode.INVALID_TYPE_VALUE.getMessage());
    }

    /** 필수 파라미터 누락 */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    protected ApiResponse<Void> handleMissingServletRequestParameterException(
            MissingServletRequestParameterException e, HttpServletResponse response) {
        log.error("MissingServletRequestParameterException: {}", e.getMessage(), e);
        response.setStatus(ErrorCode.MISSING_REQUEST_PARAMETER.getStatus().value());
        String message = "필수 파라미터 " + e.getParameterName() + "가 누락되었습니다.";
        return ApiResponse.error(
                ErrorCode.MISSING_REQUEST_PARAMETER.getCode(),
                message);
    }

    /** 지원하지 않는 HTTP 메서드 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    protected ApiResponse<Void> handleHttpRequestMethodNotSupportedException(
            HttpRequestMethodNotSupportedException e, HttpServletResponse response) {
        log.error("HttpRequestMethodNotSupportedException: {}", e.getMessage(), e);
        response.setStatus(ErrorCode.METHOD_NOT_ALLOWED.getStatus().value());
        return ApiResponse.error(
                ErrorCode.METHOD_NOT_ALLOWED.getCode(), ErrorCode.METHOD_NOT_ALLOWED.getMessage());
    }

    /** 존재하지 않는 경로 또는 정적 리소스 */
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    protected ApiResponse<Void> handleNotFoundException(
            Exception e, HttpServletResponse response) {
        log.warn("{}: {}", e.getClass().getSimpleName(), e.getMessage());
        response.setStatus(ErrorCode.RESOURCE_NOT_FOUND.getStatus().value());
        return ApiResponse.error(
                ErrorCode.RESOURCE_NOT_FOUND.getCode(),
                ErrorCode.RESOURCE_NOT_FOUND.getMessage());
    }

    /** IllegalArgumentException 처리 (잘못된 요청 파라미터 등) */
    @ExceptionHandler(IllegalArgumentException.class)
    protected ApiResponse<Void> handleIllegalArgumentException(
            IllegalArgumentException e, HttpServletResponse response) {
        log.error("IllegalArgumentException: {}", e.getMessage(), e);
        response.setStatus(ErrorCode.INVALID_INPUT_VALUE.getStatus().value());
        return ApiResponse.error(ErrorCode.INVALID_INPUT_VALUE.getCode(), e.getMessage());
    }

    /** 그 외 모든 예외 처리 */
    @ExceptionHandler(Exception.class)
    protected ApiResponse<Void> handleException(Exception e, HttpServletResponse response) {
        log.error("Exception: {}", e.getMessage(), e);
        response.setStatus(ErrorCode.INTERNAL_SERVER_ERROR.getStatus().value());
        return ApiResponse.error(
                ErrorCode.INTERNAL_SERVER_ERROR.getCode(),
                ErrorCode.INTERNAL_SERVER_ERROR.getMessage());
    }
}
