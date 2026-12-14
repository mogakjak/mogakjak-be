package com.mogakjak.mogakjak.domain.chat.security;

import com.mogakjak.mogakjak.global.auth.security.CustomUserDetails;
import org.springframework.security.core.Authentication;
import java.nio.ByteBuffer;
import java.security.Principal;
import java.util.UUID;
import java.util.regex.Pattern;

public final class ChatIdentity {
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private ChatIdentity() {}

    public static UUID parseUuid(String text) {
        if (text == null || !UUID_TEXT.matcher(text).matches()) throw ChatAccessException.invalidRequest();
        return UUID.fromString(text);
    }
    public static UUID httpUser(Principal principal) {
        if (principal instanceof Authentication authentication && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof CustomUserDetails details && !details.isDeleted()) {
            return details.getUser().getId();
        }
        throw ChatAccessException.unauthenticated();
    }
    static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
}
