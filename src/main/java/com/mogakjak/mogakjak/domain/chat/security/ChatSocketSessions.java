package com.mogakjak.mogakjak.domain.chat.security;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ChatSocketSessions {
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    public void connect(String sessionId, ChatSocketPrincipal principal) {
        if (sessionId == null || sessions.putIfAbsent(sessionId, new Session(principal)) != null) throw ChatAccessException.forbidden();
    }
    public ChatSocketPrincipal principal(String sessionId) {
        var session = sessionId == null ? null : sessions.get(sessionId);
        if (session == null) throw ChatAccessException.unauthenticated();
        return session.principal;
    }
    public void subscribe(String sessionId, String subscriptionId, ChatDestination destination) {
        var session = sessions.get(sessionId);
        if (session == null || subscriptionId == null || subscriptionId.isBlank()) throw ChatAccessException.forbidden();
        synchronized (session) {
            if (session.subscriptions.size() >= 128 || session.subscriptions.putIfAbsent(subscriptionId, destination) != null) throw ChatAccessException.forbidden();
        }
    }
    public ChatDestination destination(String sessionId, String subscriptionId) {
        var session = sessionId == null ? null : sessions.get(sessionId);
        return session == null || subscriptionId == null ? null : session.subscriptions.get(subscriptionId);
    }
    public void unsubscribe(String sessionId, String subscriptionId) {
        var session = sessionId == null ? null : sessions.get(sessionId);
        if (session != null && subscriptionId != null) { session.subscriptions.remove(subscriptionId); session.ready.remove(subscriptionId); }
    }
    public boolean markReady(String sessionId, String subscriptionId, String path) {
        var session = sessionId == null ? null : sessions.get(sessionId);
        var destination = destination(sessionId, subscriptionId);
        return session != null && destination != null && destination.chat() && destination.path().equals(path) && session.ready.add(subscriptionId);
    }
    public void revokeGroup(java.util.UUID userId, java.util.UUID groupId) {
        sessions.forEach((id, session) -> {
            if (session.principal.userId().equals(userId)) session.subscriptions.forEach((sub, destination) -> {
                if (destination.chat() && groupId.equals(destination.groupId())) unsubscribe(id, sub);
            });
        });
    }
    public void disconnect(String sessionId) { if (sessionId != null) sessions.remove(sessionId); }
    @EventListener public void disconnected(SessionDisconnectEvent event) { disconnect(event.getSessionId()); }
    private static class Session {
        final ChatSocketPrincipal principal;
        final Map<String, ChatDestination> subscriptions = new ConcurrentHashMap<>();
        final java.util.Set<String> ready = ConcurrentHashMap.newKeySet();
        Session(ChatSocketPrincipal principal) { this.principal = principal; }
    }
}
