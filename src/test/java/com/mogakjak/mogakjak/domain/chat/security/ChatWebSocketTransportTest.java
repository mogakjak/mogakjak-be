package com.mogakjak.mogakjak.domain.chat.security;

import com.mogakjak.mogakjak.global.websocket.util.StompHandler;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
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
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChatWebSocketTransportTest {
    @Test void actualTransportStopsRevokedGroupButKeepsOwnPrivateStreamAndRejectsOtherUsers() throws Exception {
        try (var context = new AnnotationConfigServletWebServerApplicationContext(Config.class)) {
            UUID user = ChatTokenAuthenticatorTest.USER, group = UUID.randomUUID();
            var access = context.getBean(GroupChatAccessPolicy.class);
            var allowed = new AtomicBoolean(true);
            doAnswer(invocation -> { if (!allowed.get()) throw ChatAccessException.forbidden(); return null; }).when(access).requireAccess(user, group);
            var client = new WebSocketStompClient(new StandardWebSocketClient());
            client.setMessageConverter(new MappingJackson2MessageConverter());
            var headers = new StompHeaders();
            headers.add("Authorization", "Bearer " + ChatTokenAuthenticatorTest.token("access", "issue114", Instant.now().plusSeconds(300), user.toString()));
            String url = "ws://127.0.0.1:" + context.getWebServer().getPort() + "/ws";
            StompSession session = null, intruder = null;
            try {
                session = client.connectAsync(url, new WebSocketHttpHeaders(), headers, new StompSessionHandlerAdapter() {}).get(10, TimeUnit.SECONDS);
                var groupMessages = new LinkedBlockingQueue<Map>(); var privateMessages = new LinkedBlockingQueue<Map>();
                String topic = "/topic/group/" + group + "/chat", personal = "/topic/user/" + user + "/poke";
                session.subscribe(topic, collector(groupMessages)); session.subscribe(personal, collector(privateMessages));
                var publisher = context.getBean(SimpMessagingTemplate.class);
                Map received = null;
                for (int i = 0; i < 20 && received == null; i++) {
                    publisher.convertAndSend(topic, Map.of("id", "before")); received = groupMessages.poll(100, TimeUnit.MILLISECONDS);
                }
                assertNotNull(received); groupMessages.clear();
                allowed.set(false);
                publisher.convertAndSend(topic, Map.of("id", "forbidden-after-revoke"));
                publisher.convertAndSend(personal, Map.of("id", "still-authorized"));
                assertEquals("still-authorized", privateMessages.poll(3, TimeUnit.SECONDS).get("id"));
                var late = groupMessages.poll(300, TimeUnit.MILLISECONDS);
                assertTrue(late == null || !late.get("id").equals("forbidden-after-revoke"));
                assertTrue(session.isConnected());
                var denied = new CompletableFuture<Boolean>();
                intruder = client.connectAsync(url, new WebSocketHttpHeaders(), headers, new StompSessionHandlerAdapter() {
                    @Override public Type getPayloadType(StompHeaders h) { return byte[].class; }
                    @Override public void handleFrame(StompHeaders h, Object payload) { denied.complete(true); }
                    @Override public void handleTransportError(StompSession s, Throwable e) { denied.complete(true); }
                }).get(10, TimeUnit.SECONDS);
                intruder.subscribe("/topic/user/" + UUID.randomUUID() + "/chat", collector(new LinkedBlockingQueue<>()));
                assertTrue(denied.get(5, TimeUnit.SECONDS));
            } finally {
                if (session != null && session.isConnected()) session.disconnect();
                if (intruder != null && intruder.isConnected()) intruder.disconnect();
                client.stop();
            }
        }
    }
    private StompFrameHandler collector(BlockingQueue<Map> queue) {
        return new StompFrameHandler() {
            @Override public Type getPayloadType(StompHeaders h) { return Map.class; }
            @Override public void handleFrame(StompHeaders h, Object value) { queue.add((Map) value); }
        };
    }

    @TestConfiguration(proxyBeanMethods = true)
    @EnableWebMvc
    @EnableWebSocketMessageBroker
    static class Config implements WebSocketMessageBrokerConfigurer {
        @Bean TomcatServletWebServerFactory webServer() throws Exception {
            var factory = new TomcatServletWebServerFactory(0); factory.setAddress(InetAddress.getByName("127.0.0.1"));
            factory.addContextCustomizers(c -> c.addServletContainerInitializer(new org.apache.tomcat.websocket.server.WsSci(), null));
            return factory;
        }
        @Bean ServletRegistrationBean<DispatcherServlet> dispatcher(WebApplicationContext context) {
            var bean = new ServletRegistrationBean<>(new DispatcherServlet(context), "/"); bean.setLoadOnStartup(1); return bean;
        }
        @Bean GroupChatAccessPolicy access() { return mock(GroupChatAccessPolicy.class); }
        @Bean ChatSocketSessions sessions() { return new ChatSocketSessions(); }
        @Bean ChatTokenAuthenticator tokens() { return new ChatTokenAuthenticator(ChatTokenAuthenticatorTest.config(), Clock.systemUTC()); }
        @Bean StompHandler inbound() { return new StompHandler(tokens(), access(), sessions(), Clock.systemUTC()); }
        @Bean ChatOutboundGuard outbound() { return new ChatOutboundGuard(sessions(), access(), Clock.systemUTC()); }
        @Override public void registerStompEndpoints(StompEndpointRegistry registry) { registry.addEndpoint("/ws"); }
        @Override public void configureMessageBroker(MessageBrokerRegistry registry) { registry.enableSimpleBroker("/topic"); }
        @Override public void configureClientInboundChannel(ChannelRegistration channel) { channel.interceptors(inbound()); }
        @Override public void configureClientOutboundChannel(ChannelRegistration channel) { channel.interceptors(outbound()); }
    }
}
