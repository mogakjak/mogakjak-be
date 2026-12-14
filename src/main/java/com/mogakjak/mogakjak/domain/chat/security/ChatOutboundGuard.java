package com.mogakjak.mogakjak.domain.chat.security;

import lombok.RequiredArgsConstructor;
import org.springframework.messaging.*;
import org.springframework.messaging.simp.*;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.stereotype.Component;
import java.time.Clock;
import com.mogakjak.mogakjak.domain.chat.realtime.GroupChatRedisSubscriber;

@Component
@RequiredArgsConstructor
public class ChatOutboundGuard implements ExecutorChannelInterceptor {
    private final ChatSocketSessions sessions;
    private final GroupChatAccessPolicy access;
    private final Clock clock;
    @Override public Message<?> preSend(Message<?> message, MessageChannel channel) { return allowed(message) ? message : null; }
    // Check again on the worker, after queueing, immediately before the transport handler.
    @Override public Message<?> beforeHandle(Message<?> message, MessageChannel channel, MessageHandler handler) {
        return allowed(message) ? message : null;
    }
    private boolean allowed(Message<?> message) {
        var headers = message.getHeaders();
        if (SimpMessageHeaderAccessor.getMessageType(headers) != SimpMessageType.MESSAGE) return true;
        String sessionId = SimpMessageHeaderAccessor.getSessionId(headers);
        String subscriptionId = SimpMessageHeaderAccessor.getSubscriptionId(headers);
        var destination = sessions.destination(sessionId, subscriptionId);
        if (destination == null || !destination.path().equals(SimpMessageHeaderAccessor.getDestination(headers))) return false;
        try {
            var principal = sessions.principal(sessionId);
            if (Boolean.TRUE.equals(headers.get(GroupChatRedisSubscriber.REVOCATION_CONTROL)) && destination.chat()
                    && principal.userId().equals(destination.userId())) return true;
            if (destination.chat()) principal.requireUnexpired(clock);
            destination.authorize(principal, access);
            return true;
        } catch (ChatAccessException e) {
            if (e.getStatus().value() != 503) sessions.unsubscribe(sessionId, subscriptionId);
            return false;
        } catch (RuntimeException e) { return false; }
    }
}
