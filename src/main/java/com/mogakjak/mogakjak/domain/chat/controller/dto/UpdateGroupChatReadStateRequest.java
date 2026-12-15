package com.mogakjak.mogakjak.domain.chat.controller.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotNull;
import com.mogakjak.mogakjak.domain.chat.service.GroupChatStorageException;

public record UpdateGroupChatReadStateRequest(
        @NotNull @JsonDeserialize(using = StrictChatTextDeserializer.class) String lastReadSequence) {
    @JsonAnySetter public void rejectUnknownProperty(String name, Object value) {
        throw new IllegalArgumentException("Unknown chat request property");
    }
    public long position() {
        try {
            if (lastReadSequence == null || !lastReadSequence.matches("0|[1-9][0-9]{0,18}")) throw new NumberFormatException();
            return Long.parseLong(lastReadSequence);
        } catch (NumberFormatException e) {
            throw new GroupChatStorageException(GroupChatStorageException.Reason.INVALID_READ_POSITION);
        }
    }
}
