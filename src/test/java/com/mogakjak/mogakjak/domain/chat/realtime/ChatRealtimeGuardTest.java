package com.mogakjak.mogakjak.domain.chat.realtime;

import com.mogakjak.mogakjak.domain.chat.security.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.messaging.*;
import org.springframework.messaging.simp.*;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.support.MessageBuilder;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChatRealtimeGuardTest {
    private final UUID me = UUID.randomUUID(), group = UUID.randomUUID();
    private final ChatSocketSessions sessions = new ChatSocketSessions();
    private final GroupChatAccessPolicy access = mock(GroupChatAccessPolicy.class);
    private final String path = "/topic/group/" + group + "/chat", personal = "/topic/user/" + me + "/chat";
    @BeforeEach void setup() {
        sessions.connect("one", new ChatSocketPrincipal(me, Instant.now().plusSeconds(60)));
        sessions.subscribe("one", "group", ChatDestination.parse(path)); sessions.subscribe("one", "personal", ChatDestination.parse(personal));
    }
    @Test void readinessIsSentOnlyOnceAfterActualBrokerRegistersExactSubscription() {
        var beans = mock(BeanFactory.class); var channel = mock(MessageChannel.class); when(beans.getBean("clientOutboundChannel", MessageChannel.class)).thenReturn(channel);
        var ready = new ChatSubscriptionReady(sessions, beans); var broker = mock(SimpleBrokerMessageHandler.class);
        var subscribe = frame(SimpMessageType.SUBSCRIBE, "group", path, false);
        ready.afterMessageHandled(subscribe, channel, mock(MessageHandler.class), null);
        ready.afterMessageHandled(subscribe, channel, broker, new IllegalArgumentException()); verifyNoInteractions(beans);
        ready.afterMessageHandled(subscribe, channel, broker, null); ready.afterMessageHandled(subscribe, channel, broker, null);
        var message = org.mockito.ArgumentCaptor.forClass(Message.class); verify(channel).send(message.capture());
        assertEquals("one", SimpMessageHeaderAccessor.getSessionId(message.getValue().getHeaders()));
        assertEquals("group", SimpMessageHeaderAccessor.getSubscriptionId(message.getValue().getHeaders()));
        var event = ChatEventJson.decode(new String((byte[])message.getValue().getPayload(), java.nio.charset.StandardCharsets.UTF_8), ChatEvents.SubscriptionReady.class);
        assertEquals("group", event.subscriptionId());
    }
    @Test void trustedRevocationControlBypassesOnlyOwnPersonalChatAndNeverGroupContent() {
        var guard = new ChatOutboundGuard(sessions, access, Clock.offset(Clock.systemUTC(), Duration.ofHours(1)));
        doThrow(ChatAccessException.unauthenticated()).when(access).requireAccount(me, true);
        assertNotNull(guard.preSend(frame(SimpMessageType.MESSAGE, "personal", personal, true), mock(MessageChannel.class)));
        assertNull(guard.preSend(frame(SimpMessageType.MESSAGE, "group", path, true), mock(MessageChannel.class)));
        assertNull(guard.preSend(frame(SimpMessageType.MESSAGE, "personal", personal, false), mock(MessageChannel.class)));
    }
    @Test void revocationRemovesAffectedGroupAcrossTabsAndKeepsOtherGroupsAndNotifications() {
        UUID other = UUID.randomUUID(); String otherPath = "/topic/group/" + other + "/chat";
        sessions.subscribe("one", "other", ChatDestination.parse(otherPath));
        sessions.connect("two", new ChatSocketPrincipal(me, Instant.now().plusSeconds(60)));
        sessions.subscribe("two", "group", ChatDestination.parse(path));
        sessions.revokeGroup(me, group);
        assertNull(sessions.destination("one", "group")); assertNull(sessions.destination("two", "group"));
        assertNotNull(sessions.destination("one", "personal")); assertNotNull(sessions.destination("one", "other"));
    }
    @Test void malformedOrUnknownRedisEventsNeverReachBroker() {
        var template = mock(SimpMessageSendingOperations.class); var subscriber = new GroupChatRedisSubscriber(template, access, sessions);
        for (var channel : ChatEvents.Channel.values()) subscriber.onMessage(new org.springframework.data.redis.connection.DefaultMessage(
                channel.redisName().getBytes(java.nio.charset.StandardCharsets.UTF_8), "{bad raw content".getBytes(java.nio.charset.StandardCharsets.UTF_8)), null);
        subscriber.onMessage(new org.springframework.data.redis.connection.DefaultMessage("chat".getBytes(), "{}".getBytes()), null);
        verifyNoInteractions(template);
    }
    @Test void retryDelayGrowsToSixtySecondsAndPersistsOnlyErrorClass() {
        var now = LocalDateTime.of(2026,12,14,0,0);
        var row = ChatOutbox.create(ChatEvents.Channel.MESSAGE, "{}", now);
        for (int seconds : new int[]{1,2,4,8,16,32,60,60}) {
            row.retry(now, new IllegalStateException("do not retain credentials or message content"));
            assertEquals(now.plusSeconds(seconds), row.getNextAttemptAt()); assertEquals("IllegalStateException", row.getLastErrorType());
        }
    }
    private Message<byte[]> frame(SimpMessageType type, String subscription, String destination, boolean control) {
        var h = SimpMessageHeaderAccessor.create(type); h.setSessionId("one"); h.setSubscriptionId(subscription); h.setDestination(destination);
        if (control) h.setHeader(GroupChatRedisSubscriber.REVOCATION_CONTROL, true);
        return MessageBuilder.createMessage(new byte[0], h.getMessageHeaders());
    }
}
