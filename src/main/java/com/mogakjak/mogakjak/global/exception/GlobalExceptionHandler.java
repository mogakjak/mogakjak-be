package com.mogakjak.mogakjak.global.exception;

import com.mogakjak.mogakjak.global.common.ApiResponse;
import com.mogakjak.mogakjak.domain.chat.security.ChatAccessException;
import com.mogakjak.mogakjak.domain.chat.security.ChatHttpPaths;
import jakarta.servlet.http.HttpServletRequest;
import com.mogakjak.mogakjak.global.exception.status.ErrorCode;
import com.mogakjak.mogakjak.global.exception.status.StatusCode;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Slf4j
@RestControllerAdvice
@Hidden
public class GlobalExceptionHandler {

    @ExceptionHandler(ChatAccessException.class)
    public ResponseEntity<ChatAccessException.ErrorBody> handleChatAccess(ChatAccessException e) {
        return ResponseEntity.status(e.getStatus()).contentType(MediaType.APPLICATION_JSON).body(e.toBody());
    }

    @ExceptionHandler(CustomException.class)
    public ResponseEntity<ApiResponse<Void>> handleCustomException(CustomException e) {
        StatusCode errorCode = e.getStatusCode();
        log.warn("CustomException occurred: {}", errorCode.getMessage());
        ApiResponse<Void> errorResponse = ApiResponse.error(errorCode);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new ResponseEntity<>(errorResponse, headers, errorCode.getHttpStatus());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<ApiResponse<Void>> handleInvalidRequest(Exception e) {
        log.warn("Invalid request: {}", e.getClass().getSimpleName());
        return ResponseEntity.status(ErrorCode.INVALID_INPUT_VALUE.getHttpStatus())
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.error(ErrorCode.INVALID_INPUT_VALUE));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> handleException(Exception e, HttpServletRequest request) {
        if (ChatHttpPaths.isChatApi(request)) {
            if (e instanceof org.springframework.web.ErrorResponse frameworkError) {
                int status = frameworkError.getStatusCode().value();
                return ResponseEntity.status(status).headers(frameworkError.getHeaders()).contentType(MediaType.APPLICATION_JSON)
                        .body(new ChatAccessException.ErrorBody(status, "지원하지 않는 채팅 요청입니다.", null, "CHAT_INVALID_REQUEST"));
            }
            if (e instanceof org.springframework.dao.TransientDataAccessException
                    || e instanceof org.springframework.dao.DataAccessResourceFailureException) {
                return handleChatAccess(ChatAccessException.unavailable());
            }
            log.error("Unexpected chat exception: type={}, requestId={}", e.getClass().getSimpleName(), request.getAttribute("chatRequestId"));
            return ResponseEntity.status(500).contentType(MediaType.APPLICATION_JSON)
                    .body(new ChatAccessException.ErrorBody(500, "채팅 요청을 처리할 수 없습니다.", null, "CHAT_INTERNAL_ERROR"));
        }
        log.error("Unexpected exception occurred", e);
        ApiResponse<Void> errorResponse = ApiResponse.error(ErrorCode.INTERNAL_SERVER_ERROR);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new ResponseEntity<>(errorResponse, headers, ErrorCode.INTERNAL_SERVER_ERROR.getHttpStatus());
    }
}
