package com.mogakjak.mogakjak.domain.chat.security;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public class ChatAccessException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private ChatAccessException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static ChatAccessException unauthenticated() {
        return new ChatAccessException(HttpStatus.UNAUTHORIZED, "CHAT_AUTH_REQUIRED", "유효한 인증이 필요합니다.");
    }
    public static ChatAccessException forbidden() {
        return new ChatAccessException(HttpStatus.FORBIDDEN, "CHAT_ACCESS_DENIED", "채팅에 접근할 수 없습니다.");
    }
    public static ChatAccessException groupNotFound() {
        return new ChatAccessException(HttpStatus.NOT_FOUND, "CHAT_GROUP_NOT_FOUND", "그룹을 찾을 수 없습니다.");
    }
    public static ChatAccessException unavailable() {
        return new ChatAccessException(HttpStatus.SERVICE_UNAVAILABLE, "CHAT_TEMPORARILY_UNAVAILABLE", "일시적으로 채팅 권한을 확인할 수 없습니다.");
    }
    public static ChatAccessException invalidRequest() {
        return new ChatAccessException(HttpStatus.BAD_REQUEST, "CHAT_INVALID_REQUEST", "잘못된 채팅 요청입니다.");
    }
    public static ChatAccessException invalidSender() {
        return new ChatAccessException(HttpStatus.BAD_REQUEST, "CHAT_INVALID_SENDER", "잘못된 발신자 조회 요청입니다.");
    }

    public ErrorBody toBody() {
        return new ErrorBody(status.value(), getMessage(), null, code);
    }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    public record ErrorBody(int statusCode, String message, Object data, String code) {}
}
