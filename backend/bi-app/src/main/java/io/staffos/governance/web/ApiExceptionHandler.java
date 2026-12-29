package io.staffos.governance.web;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps exceptions to {@link ApiError} bodies with the error code's HTTP status. */
@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(BiException.class)
    public ResponseEntity<ApiError> bi(BiException e) {
        if (e.code() == ErrorCode.INTERNAL) {
            LOG.error("Internal error", e);
        }
        ResponseEntity.BodyBuilder response = ResponseEntity.status(e.code().httpStatus());
        if (e.details().get("retryAfterSeconds") instanceof Number seconds) {
            // 事件流、下载等接口的 Accept 可能只声明成功类型。限流仍需交付 429 和重试时间。
            response.contentType(MediaType.APPLICATION_JSON);
            response.header(HttpHeaders.RETRY_AFTER, String.valueOf(seconds.longValue()));
        }
        return response.body(
                new ApiError(e.code().name(), String.valueOf(e.getMessage()), e.details()));
    }

    @ExceptionHandler({
        MethodArgumentNotValidException.class,
        HttpMessageNotReadableException.class
    })
    public ResponseEntity<ApiError> badRequest(Exception e) {
        return ResponseEntity.badRequest()
                .body(new ApiError(ErrorCode.INVALID_QUERY.name(), "请求格式不正确", Map.of()));
    }
}
