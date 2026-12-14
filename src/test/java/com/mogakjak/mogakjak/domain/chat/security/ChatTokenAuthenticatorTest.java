package com.mogakjak.mogakjak.domain.chat.security;

import com.mogakjak.mogakjak.global.config.JwtConfig;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ChatTokenAuthenticatorTest {
    static final String SECRET = "issue114-test-key-at-least-32-bytes-long";
    static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");
    static final UUID USER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    static JwtConfig config() {
        var config = new JwtConfig();
        config.setSecretKey(SECRET); config.setIssuer("issue114");
        config.setAccessTokenExpiration(Duration.ofMinutes(5)); config.setRefreshTokenExpiration(Duration.ofDays(1));
        return config;
    }
    static String token(String type, String issuer, Instant expiry, String userId) {
        var builder = Jwts.builder().subject("user@example.com").issuer(issuer).claim("typ", type).claim("userId", userId);
        if (expiry != null) builder.expiration(Date.from(expiry));
        return builder.signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();
    }
    @Test void acceptsOnlySignedAccessIdentityWithIssuerAndExpiration() {
        var auth = new ChatTokenAuthenticator(config(), Clock.fixed(NOW, ZoneOffset.UTC));
        var identity = auth.authenticate(token("access", "issue114", NOW.plusSeconds(60), USER.toString()));
        assertEquals(USER, identity.userId());
        assertEquals(NOW.plusSeconds(60), identity.expiresAt());
    }
    @Test void rejectsRefreshWrongIssuerMissingExpiryMalformedUuidAndTampering() {
        var auth = new ChatTokenAuthenticator(config(), Clock.fixed(NOW, ZoneOffset.UTC));
        for (String token : List.of(
                token("refresh", "issue114", NOW.plusSeconds(60), USER.toString()),
                token("access", "other", NOW.plusSeconds(60), USER.toString()),
                token("access", "issue114", null, USER.toString()),
                token("access", "issue114", NOW.plusSeconds(60), "1-1-1-1-1"),
                "invalid", token("access", "issue114", NOW.plusSeconds(60), USER.toString()) + "broken")) {
            assertEquals(401, assertThrows(ChatAccessException.class, () -> auth.authenticate(token)).getStatus().value());
        }
    }
    @Test void rejectsExpiryAtExactBoundaryAndAfterExpiry() {
        var auth = new ChatTokenAuthenticator(config(), Clock.fixed(NOW, ZoneOffset.UTC));
        for (Instant expiry : List.of(NOW, NOW.minusSeconds(1)))
            assertThrows(ChatAccessException.class, () -> auth.authenticate(token("access", "issue114", expiry, USER.toString())));
    }
}
