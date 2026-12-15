package com.mogakjak.mogakjak.domain.chat.security;

import com.mogakjak.mogakjak.domain.chat.controller.dto.GroupChatResponses;
import com.mogakjak.mogakjak.domain.chat.realtime.*;
import com.mogakjak.mogakjak.domain.user.entity.GroupRole;
import com.mogakjak.mogakjak.global.websocket.util.StompHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.*;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.config.*;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import java.lang.reflect.Type;
import java.net.InetAddress;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "ISSUE116_REDIS_PORT", matches = "33616")
class ChatRealtimeTransportTest {
    @Test void twoServersDeliverToSenderTabsAndPeersAndRevokeOnlyAffectedChat() throws Exception {
        try (var first = new AnnotationConfigServletWebServerApplicationContext(Config.class);
             var second = new AnnotationConfigServletWebServerApplicationContext(Config.class)) {
            UUID me = ChatTokenAuthenticatorTest.USER, peer = UUID.randomUUID(), group = UUID.randomUUID();
            String topic = "/topic/group/" + group + "/chat";
            var client = new WebSocketStompClient(new StandardWebSocketClient()); client.setMessageConverter(new MappingJackson2MessageConverter());
            var connections = new ArrayList<StompSession>();
            try {
                var tab1 = connect(client, first, me); connections.add(tab1);
                var tab2 = connect(client, second, me); connections.add(tab2);
                var other = connect(client, second, peer); connections.add(other);
                var sender1 = subscribeReady(tab1, topic); var sender2 = subscribeReady(tab2, topic); var receiver = subscribeReady(other, topic);
                var unrelated = subscribeReady(other, "/topic/group/" + UUID.randomUUID() + "/chat");
                var personal1 = subscribeReady(tab1, "/topic/user/" + me + "/chat");
                var personal2 = subscribeReady(tab2, "/topic/user/" + me + "/chat");
                var redis = first.getBean(StringRedisTemplate.class);
                var read = new ChatEvents.DirectedReadState(me, new ChatEvents.ReadStateUpdated(group, 9007199254740993L));
                redis.convertAndSend("group-chat-read-state", ChatEventJson.encode(read));
                for (var queue : List.of(personal1, personal2)) {
                    var frame = requireFrame(queue); assertEquals("CHAT_READ_STATE_UPDATED", frame.get("type"));
                    assertEquals("9007199254740993", frame.get("lastReadSequence")); assertFalse(frame.containsKey("hasNew"));
                }
                assertNull(sender1.poll(100, TimeUnit.MILLISECONDS)); assertNull(receiver.poll(100, TimeUnit.MILLISECONDS));
                var dto = new GroupChatResponses.Message(UUID.randomUUID(), group, "9007199254740993", UUID.randomUUID(), "😀 original\ntext",
                        OffsetDateTime.now(ZoneOffset.ofHours(9)), new GroupChatResponses.Sender(me, "sender", null, GroupRole.HOST, false));
                var event = new ChatEvents.MessageCreated(dto);
                assertEquals(2L, redis.convertAndSend("group-chat-message", ChatEventJson.encode(event)));
                for (var queue : List.of(sender1, sender2, receiver)) {
                    var frame = requireFrame(queue); assertEquals("CHAT_MESSAGE_CREATED", frame.get("type"));
                    var value = (Map<?,?>) frame.get("message");
                    assertEquals(dto.id().toString(), value.get("id")); assertEquals(dto.sequence(), value.get("sequence"));
                    assertEquals(dto.clientMessageId().toString(), value.get("clientMessageId")); assertEquals(dto.content(), value.get("content"));
                }
                assertNull(unrelated.poll(150, TimeUnit.MILLISECONDS));
                redis.convertAndSend("group-chat-sender-invalidated", ChatEventJson.encode(new ChatEvents.SendersInvalidated(group, List.of(me, peer))));
                for (var queue : List.of(sender1, sender2, receiver)) assertEquals("CHAT_SENDERS_INVALIDATED", requireFrame(queue).get("type"));

                // A delayed leave event after a successful rejoin must not revoke the fresh subscription.
                var revoke = new ChatEvents.DirectedRevocation(me, new ChatEvents.AccessRevoked(group, ChatEvents.Reason.MEMBERSHIP_ENDED));
                redis.convertAndSend("group-chat-access-revoked", ChatEventJson.encode(revoke));
                assertNull(personal1.poll(150, TimeUnit.MILLISECONDS)); assertNull(personal2.poll(150, TimeUnit.MILLISECONDS));

                // Existing notification streams share the same connection and remain usable.
                var poke = new LinkedBlockingQueue<Map>(); var focus = new LinkedBlockingQueue<Map>(); var cheer = new LinkedBlockingQueue<Map>();
                tab1.subscribe("/topic/user/" + me + "/poke", collector(poke));
                tab1.subscribe("/topic/user/" + me + "/focus-notification", collector(focus));
                tab1.subscribe("/topic/user/" + me + "/cheer", collector(cheer));
                for (var context : List.of(first, second)) {
                    context.getBean(Permissions.class).revoked.add(me);
                }
                redis.convertAndSend("group-chat-access-revoked", ChatEventJson.encode(revoke));
                assertEquals("MEMBERSHIP_ENDED", requireFrame(personal1).get("reason")); assertEquals("MEMBERSHIP_ENDED", requireFrame(personal2).get("reason"));
                redis.convertAndSend("group-chat-message", ChatEventJson.encode(event));
                assertEquals("CHAT_MESSAGE_CREATED", requireFrame(receiver).get("type"));
                assertNull(sender1.poll(150, TimeUnit.MILLISECONDS)); assertNull(sender2.poll(150, TimeUnit.MILLISECONDS));
                var publisher = first.getBean(SimpMessagingTemplate.class);
                for (var kind : List.of("poke", "focus-notification", "cheer")) publisher.convertAndSend("/topic/user/" + me + "/" + kind, Map.of("kind", kind));
                assertEquals("poke", requireFrame(poke).get("kind")); assertEquals("focus-notification", requireFrame(focus).get("kind")); assertEquals("cheer", requireFrame(cheer).get("kind"));
                assertTrue(tab1.isConnected()); assertTrue(tab2.isConnected());

                // Account removal still delivers this one advisory control, without allowing message content.
                for (var context : List.of(first, second)) {
                    context.getBean(Permissions.class).deleted.add(me);
                }
                redis.convertAndSend("group-chat-access-revoked", ChatEventJson.encode(new ChatEvents.DirectedRevocation(me,
                        new ChatEvents.AccessRevoked(group, ChatEvents.Reason.ACCOUNT_DELETED))));
                assertEquals("ACCOUNT_DELETED", requireFrame(personal1).get("reason")); assertEquals("ACCOUNT_DELETED", requireFrame(personal2).get("reason"));
            } finally {
                for (var session : connections) if (session.isConnected()) session.disconnect();
                client.stop();
            }
        }
    }
    private StompSession connect(WebSocketStompClient client, AnnotationConfigServletWebServerApplicationContext context, UUID user) throws Exception {
        var headers = new StompHeaders(); headers.add("Authorization", "Bearer " + ChatTokenAuthenticatorTest.token("access", "issue114", Instant.now().plusSeconds(300), user.toString()));
        return client.connectAsync("ws://127.0.0.1:" + context.getWebServer().getPort() + "/ws", new WebSocketHttpHeaders(), headers, new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
    }
    private LinkedBlockingQueue<Map> subscribeReady(StompSession session, String topic) throws Exception {
        var queue = new LinkedBlockingQueue<Map>(); var subscription = session.subscribe(topic, collector(queue));
        var ready = requireFrame(queue); assertEquals("CHAT_SUBSCRIPTION_READY", ready.get("type")); assertEquals(subscription.getSubscriptionId(), ready.get("subscriptionId"));
        return queue;
    }
    private Map requireFrame(BlockingQueue<Map> queue) throws Exception { var frame = queue.poll(5, TimeUnit.SECONDS); assertNotNull(frame); return frame; }
    private StompFrameHandler collector(BlockingQueue<Map> queue) {
        return new StompFrameHandler() {
            @Override public Type getPayloadType(StompHeaders h) { return Map.class; }
            @Override public void handleFrame(StompHeaders h, Object value) { queue.add((Map) value); }
        };
    }
    static class Permissions {
        final Set<UUID> revoked = ConcurrentHashMap.newKeySet();
        final Set<UUID> deleted = ConcurrentHashMap.newKeySet();
    }
    @TestConfiguration(proxyBeanMethods = true)
    @EnableWebMvc @EnableWebSocketMessageBroker
    static class Config implements WebSocketMessageBrokerConfigurer {
        @org.springframework.beans.factory.annotation.Autowired BeanFactory beans;
        @Bean TomcatServletWebServerFactory webServer() throws Exception {
            var factory = new TomcatServletWebServerFactory(0); factory.setAddress(InetAddress.getByName("127.0.0.1"));
            factory.addContextCustomizers(c -> c.addServletContainerInitializer(new org.apache.tomcat.websocket.server.WsSci(), null)); return factory;
        }
        @Bean ServletRegistrationBean<DispatcherServlet> dispatcher(WebApplicationContext context) { var bean = new ServletRegistrationBean<>(new DispatcherServlet(context), "/"); bean.setLoadOnStartup(1); return bean; }
        @Bean Permissions permissions() { return new Permissions(); }
        @Bean GroupChatAccessPolicy access() {
            var permissions = permissions();
            return mock(GroupChatAccessPolicy.class, invocation -> {
                if (Set.of("requireAccount", "requireAccess").contains(invocation.getMethod().getName())) {
                    UUID user = invocation.getArgument(0);
                    if (permissions.deleted.contains(user)) throw ChatAccessException.unauthenticated();
                    if (invocation.getMethod().getName().equals("requireAccess") && permissions.revoked.contains(user)) throw ChatAccessException.forbidden();
                }
                return org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);
            });
        }
        @Bean ChatSocketSessions sessions() { return new ChatSocketSessions(); }
        @Bean ChatTokenAuthenticator tokens() { return new ChatTokenAuthenticator(ChatTokenAuthenticatorTest.config(), Clock.systemUTC()); }
        @Bean StompHandler inbound() { return new StompHandler(tokens(), access(), sessions(), Clock.systemUTC()); }
        @Bean ChatOutboundGuard outbound() { return new ChatOutboundGuard(sessions(), access(), Clock.systemUTC()); }
        @Bean ChatSubscriptionReady ready() { return new ChatSubscriptionReady(sessions(), beans); }
        @Bean LettuceConnectionFactory redisConnection() { return new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(System.getenv("ISSUE116_REDIS_PORT"))); }
        @Bean StringRedisTemplate redis() { return new StringRedisTemplate(redisConnection()); }
        @Bean GroupChatRedisSubscriber subscriber(SimpMessagingTemplate template) { return new GroupChatRedisSubscriber(template, access(), sessions()); }
        @Bean RedisMessageListenerContainer listeners(GroupChatRedisSubscriber subscriber) {
            var container = new RedisMessageListenerContainer(); container.setConnectionFactory(redisConnection());
            for (var channel : ChatEvents.Channel.values()) container.addMessageListener(subscriber, new ChannelTopic(channel.redisName())); return container;
        }
        @Override public void registerStompEndpoints(StompEndpointRegistry registry) { registry.setPreserveReceiveOrder(true); registry.addEndpoint("/ws"); }
        @Override public void configureMessageBroker(MessageBrokerRegistry registry) { registry.enableSimpleBroker("/topic"); registry.setPreservePublishOrder(true); }
        @Override public void configureClientInboundChannel(ChannelRegistration channel) { channel.interceptors(inbound(), ready()); }
        @Override public void configureClientOutboundChannel(ChannelRegistration channel) { channel.interceptors(outbound()); }
    }
}
