package com.mogakjak.mogakjak.domain.chat.security;

import com.mogakjak.mogakjak.global.config.JwtConfig;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.security.Keys;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Date;

@Component
@RequiredArgsConstructor
public class ChatTokenAuthenticator {
    private final JwtConfig config;
    private final Clock clock;

    public ChatSocketPrincipal authenticate(String token) {
        if (token == null || token.isBlank()) throw ChatAccessException.unauthenticated();
        try {
            var claims = Jwts.parser()
                    .verifyWith(Keys.hmacShaKeyFor(config.getSecretKey().getBytes(StandardCharsets.UTF_8)))
                    .requireIssuer(config.getIssuer()).clock(() -> Date.from(clock.instant())).build()
                    .parseSignedClaims(token).getPayload();
            if (!"access".equals(claims.get("typ", String.class)) || claims.getExpiration() == null) {
                throw ChatAccessException.unauthenticated();
            }
            var principal = new ChatSocketPrincipal(ChatIdentity.parseUuid(claims.get("userId", String.class)),
                    claims.getExpiration().toInstant());
            principal.requireUnexpired(clock);
            return principal;
        } catch (JwtException | IllegalArgumentException | ChatAccessException e) {
            throw ChatAccessException.unauthenticated();
        }
    }
}
