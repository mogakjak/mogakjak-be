package com.mogakjak.mogakjak.global.websocket.util;

import com.mogakjak.mogakjak.domain.chat.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.*;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.messaging.support.*;
import org.springframework.stereotype.Component;
import java.time.Clock;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class StompHandler implements ChannelInterceptor {
    private final ChatTokenAuthenticator tokens;
    private final GroupChatAccessPolicy access;
    private final ChatSocketSessions sessions;
    private final Clock clock;

    @Override public Message<?> preSend(Message<?> message, MessageChannel channel) {
        var accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) throw new MessageDeliveryException("STOMP headers required");
        var command = accessor.getCommand();
        if (command == null) return message;
        try {
            String sessionId = accessor.getSessionId();
            if (command == StompCommand.CONNECT || command == StompCommand.STOMP) {
                String header = accessor.getFirstNativeHeader("Authorization");
                Map<String, Object> attributes = accessor.getSessionAttributes();
                Object cookieToken = attributes == null ? null : attributes.remove("token");
                accessor.removeNativeHeader("Authorization");
                String token = header != null ? (header.startsWith("Bearer ") ? header.substring(7).trim() : null)
                        : cookieToken instanceof String value ? value : null;
                var principal = tokens.authenticate(token);
                access.requireAccount(principal.userId(), false);
                sessions.connect(sessionId, principal);
                accessor.setUser(principal);
                return message;
            }
            if (command == StompCommand.DISCONNECT) { sessions.disconnect(sessionId); return message; }
            if (command == StompCommand.UNSUBSCRIBE) {
                sessions.unsubscribe(sessionId, accessor.getSubscriptionId()); return message;
            }
            var principal = sessions.principal(sessionId);
            if (accessor.getUser() != null && !principal.getName().equals(accessor.getUser().getName())) throw ChatAccessException.forbidden();
            // Deny server-only MESSAGE/CONNECTED/etc too, not just ordinary client SEND.
            if (command != StompCommand.SUBSCRIBE) throw ChatAccessException.forbidden();
            if (command == StompCommand.SUBSCRIBE) {
                if (accessor.getFirstNativeHeader("selector") != null) throw ChatAccessException.invalidRequest();
                var destination = ChatDestination.parse(accessor.getDestination());
                if (destination.chat()) principal.requireUnexpired(clock);
                destination.authorize(principal, access);
                sessions.subscribe(sessionId, accessor.getSubscriptionId(), destination);
            }
            return message;
        } catch (ChatAccessException e) { throw new MessageDeliveryException(e.getCode()); }
    }
}
