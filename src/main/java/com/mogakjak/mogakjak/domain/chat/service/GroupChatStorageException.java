package com.mogakjak.mogakjak.domain.chat.service;

import lombok.Getter;

@Getter
public class GroupChatStorageException extends RuntimeException {
    private final Reason reason;

    public GroupChatStorageException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public enum Reason {
        GROUP_NOT_FOUND, SENDER_NOT_FOUND, EMPTY_CONTENT, CONTENT_TOO_LONG, INVALID_CONTENT,
        IDEMPOTENCY_CONFLICT, INVALID_CURSOR, INVALID_READ_POSITION
    }
}
