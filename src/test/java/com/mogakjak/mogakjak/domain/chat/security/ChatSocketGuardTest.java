package com.mogakjak.mogakjak.domain.chat.security;

import com.mogakjak.mogakjak.global.websocket.util.StompHandler;
import org.junit.jupiter.api.*;
import org.springframework.messaging.*;
import org.springframework.messaging.simp.*;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.messaging.support.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChatSocketGuardTest {
    private final UUID me = ChatTokenAuthenticatorTest.USER;
    private final UUID group = UUID.randomUUID();
    private final Clock clock = Clock.fixed(ChatTokenAuthenticatorTest.NOW, ZoneOffset.UTC);
    private final GroupChatAccessPolicy access = mock(GroupChatAccessPolicy.class);
    private final ChatTokenAuthenticator tokens = mock(ChatTokenAuthenticator.class);
    private final ChatSocketSessions sessions = new ChatSocketSessions();
    private final StompHandler inbound = new StompHandler(tokens, access, sessions, clock);
    private final ChatOutboundGuard outbound = new ChatOutboundGuard(sessions, access, clock);
    private final String path = "/topic/group/" + group + "/chat";

    @BeforeEach void connect() {
        when(tokens.authenticate("valid")).thenReturn(new ChatSocketPrincipal(me, clock.instant().plusSeconds(60)));
        var headers = StompHeaderAccessor.create(StompCommand.CONNECT);
        headers.setSessionId("s1"); headers.setNativeHeader("Authorization", "Bearer valid");
        var attrs = new HashMap<String, Object>(); attrs.put("token", "stale-cookie"); headers.setSessionAttributes(attrs);
        inbound.preSend(packet(headers), mock(MessageChannel.class));
        assertEquals(me.toString(), headers.getUser().getName());
        assertNull(headers.getFirstNativeHeader("Authorization")); assertFalse(attrs.containsKey("token"));
    }
    @Test void bindsIdentityAndRejectsPersonalImpersonationWildcardAndLegacySubscriptions() {
        subscribe("own", "/topic/user/" + me + "/chat");
        for (String destination : List.of("/topic/user/" + UUID.randomUUID() + "/chat", "/topic/user/" + me + "/**",
                "/topic/group/*/chat", "/topic/" + UUID.randomUUID(), "/publish/" + group, path + "/extra")) {
            assertThrows(MessageDeliveryException.class, () -> subscribe(UUID.randomUUID().toString(), destination));
        }
    }
    @Test void rejectsAllClientSendIncludingBrokerInjectionAndForgedSender() {
        for (var command : List.of(StompCommand.SEND, StompCommand.MESSAGE, StompCommand.CONNECTED, StompCommand.ERROR, StompCommand.RECEIPT)) {
          for (String destination : List.of(path, "/topic/user/" + me + "/chat", "/publish/" + group)) {
            var headers = StompHeaderAccessor.create(command);
            headers.setSessionId("s1"); headers.setDestination(destination); headers.setNativeHeader("userId", UUID.randomUUID().toString());
            assertThrows(MessageDeliveryException.class, () -> inbound.preSend(packet(headers), mock(MessageChannel.class)));
          }
        }
    }
    @Test void rechecksQueuedMessageAfterRevocationWithoutEndingOtherSubscriptions() {
        subscribe("chat", path); subscribe("personal", "/topic/user/" + me + "/poke");
        var queued = delivery("chat", path);
        assertNotNull(outbound.preSend(queued, mock(MessageChannel.class)));
        doThrow(ChatAccessException.forbidden()).when(access).requireAccess(me, group);
        assertNull(outbound.beforeHandle(queued, mock(MessageChannel.class), mock(MessageHandler.class)));
        assertNull(sessions.destination("s1", "chat"));
        assertNotNull(outbound.preSend(delivery("personal", "/topic/user/" + me + "/poke"), mock(MessageChannel.class)));
    }
    @Test void failsClosedOnDependencyFailureButAllowsRecoveryWithoutLosingSubscription() {
        subscribe("chat", path);
        doThrow(ChatAccessException.unavailable()).when(access).requireAccess(me, group);
        assertNull(outbound.preSend(delivery("chat", path), mock(MessageChannel.class)));
        assertNotNull(sessions.destination("s1", "chat"));
        doNothing().when(access).requireAccess(me, group);
        assertNotNull(outbound.preSend(delivery("chat", path), mock(MessageChannel.class)));
    }
    @Test void expiredSessionCannotReceiveAndDisconnectCannotReuseOldIdentity() {
        subscribe("chat", path);
        var expired = new ChatOutboundGuard(sessions, access, Clock.offset(clock, Duration.ofMinutes(2)));
        assertNull(expired.preSend(delivery("chat", path), mock(MessageChannel.class)));
        sessions.disconnect("s1");
        assertThrows(MessageDeliveryException.class, () -> subscribe("new", path));
    }
    @Test void duplicateSubscriptionIdAndWrongOutboundRouteAreRejected() {
        subscribe("chat", path);
        assertThrows(MessageDeliveryException.class, () -> subscribe("chat", "/topic/user/" + me + "/chat"));
        assertNull(outbound.preSend(delivery("chat", "/topic/user/" + me + "/chat"), mock(MessageChannel.class)));
    }
    @Test void existingPersonalNotificationLifetimeIsPreservedAfterChatTokenExpiry() {
        String personal = "/topic/user/" + me + "/poke";
        subscribe("personal", personal);
        var later = Clock.offset(clock, Duration.ofMinutes(2));
        var oldStream = new ChatOutboundGuard(sessions, access, later);
        assertNotNull(oldStream.preSend(delivery("personal", personal), mock(MessageChannel.class)));
        var newInbound = new StompHandler(tokens, access, sessions, later);
        var headers = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        headers.setSessionId("s1"); headers.setSubscriptionId("expired-chat"); headers.setDestination(path);
        assertThrows(MessageDeliveryException.class, () -> newInbound.preSend(packet(headers), mock(MessageChannel.class)));
    }
    @Test void rejectsClientSelectorThatCouldSuppressReadinessOrMessages() {
        var h = StompHeaderAccessor.create(StompCommand.SUBSCRIBE); h.setSessionId("s1"); h.setSubscriptionId("selector"); h.setDestination(path);
        h.setNativeHeader("selector", "false");
        assertThrows(MessageDeliveryException.class, () -> inbound.preSend(packet(h), mock(MessageChannel.class)));
    }
    private void subscribe(String id, String destination) {
        var h = StompHeaderAccessor.create(StompCommand.SUBSCRIBE); h.setSessionId("s1"); h.setSubscriptionId(id); h.setDestination(destination);
        inbound.preSend(packet(h), mock(MessageChannel.class));
    }
    private Message<byte[]> packet(StompHeaderAccessor h) {
        h.setLeaveMutable(true); return MessageBuilder.createMessage(new byte[0], h.getMessageHeaders());
    }
    private Message<byte[]> delivery(String id, String destination) {
        var h = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE); h.setSessionId("s1"); h.setSubscriptionId(id); h.setDestination(destination);
        return MessageBuilder.createMessage(new byte[]{1}, h.getMessageHeaders());
    }
}
