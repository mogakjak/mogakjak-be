package com.mogakjak.mogakjak.domain.chat.controller;

import com.mogakjak.mogakjak.domain.chat.security.ChatAccessException;
import com.mogakjak.mogakjak.domain.chat.service.GroupChatStorageException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {GroupChatController.class, GroupChatStateController.class})
public class GroupChatExceptionAdvice {
    @ExceptionHandler(ChatAccessException.class)
    public ResponseEntity<ChatAccessException.ErrorBody> access(ChatAccessException e) {
        return ResponseEntity.status(e.getStatus()).body(e.toBody());
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ChatAccessException.ErrorBody> input(Exception e) { return access(ChatAccessException.invalidRequest()); }

    @ExceptionHandler(GroupChatStorageException.class)
    public ResponseEntity<ChatAccessException.ErrorBody> storage(GroupChatStorageException e) {
        HttpStatus status = switch (e.getReason()) {
            case IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT;
            case GROUP_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case SENDER_NOT_FOUND -> HttpStatus.UNAUTHORIZED;
            default -> HttpStatus.BAD_REQUEST;
        };
        String code = switch (e.getReason()) {
            case INVALID_CONTENT -> "CHAT_INVALID_REQUEST";
            case SENDER_NOT_FOUND -> "CHAT_AUTH_REQUIRED";
            default -> "CHAT_" + e.getReason().name();
        };
        String message = switch (e.getReason()) {
            case EMPTY_CONTENT -> "빈 메시지는 전송할 수 없습니다.";
            case CONTENT_TOO_LONG -> "메시지는 최대 2,000자까지 전송할 수 있습니다.";
            case IDEMPOTENCY_CONFLICT -> "같은 요청 ID에 다른 내용을 사용할 수 없습니다.";
            case GROUP_NOT_FOUND -> "그룹을 찾을 수 없습니다.";
            case SENDER_NOT_FOUND -> "유효한 인증이 필요합니다.";
            default -> "잘못된 채팅 요청입니다.";
        };
        return ResponseEntity.status(status).body(new ChatAccessException.ErrorBody(status.value(), message, null, code));
    }
}
