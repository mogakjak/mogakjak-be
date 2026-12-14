package com.mogakjak.mogakjak.domain.chat.controller.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record SendGroupChatRequest(
        @NotNull @JsonDeserialize(using = StrictChatUuidDeserializer.class) UUID clientMessageId,
        @NotNull @JsonDeserialize(using = StrictChatTextDeserializer.class) String content) {
    @JsonAnySetter public void rejectUnknownProperty(String name, Object value) {
        throw new IllegalArgumentException("Unknown chat request property");
    }
}
