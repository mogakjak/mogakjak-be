package com.mogakjak.mogakjak.domain.chat.security;

import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

public record ChatSocketPrincipal(UUID userId, Instant expiresAt) implements Principal {
    @Override public String getName() { return userId.toString(); }
    public void requireUnexpired(Clock clock) {
        if (expiresAt == null || !clock.instant().isBefore(expiresAt)) throw ChatAccessException.unauthenticated();
    }
}
