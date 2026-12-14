package com.mogakjak.mogakjak.domain.chat.controller.dto;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.mogakjak.mogakjak.domain.chat.security.ChatIdentity;
import java.io.IOException;
import java.util.UUID;

public class StrictChatUuidDeserializer extends JsonDeserializer<UUID> {
    @Override public UUID deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (!parser.hasToken(JsonToken.VALUE_STRING)) return (UUID) context.handleUnexpectedToken(UUID.class, parser);
        try { return ChatIdentity.parseUuid(parser.getText()); }
        catch (RuntimeException e) { throw context.weirdStringException(parser.getText(), UUID.class, "36-character UUID required"); }
    }
}
