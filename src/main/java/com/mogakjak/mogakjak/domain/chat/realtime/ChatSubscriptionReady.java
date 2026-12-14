package com.mogakjak.mogakjak.domain.chat.realtime;

import com.mogakjak.mogakjak.domain.chat.security.ChatSocketSessions;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.messaging.*;
import org.springframework.messaging.simp.*;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.support.*;
import org.springframework.stereotype.Component;
import org.springframework.util.MimeTypeUtils;
import java.nio.charset.StandardCharsets;

@Slf4j
@Component
@RequiredArgsConstructor
public class ChatSubscriptionReady implements ExecutorChannelInterceptor {
    private final ChatSocketSessions sessions;
    private final BeanFactory beans;

    @Override public void afterMessageHandled(Message<?> message, MessageChannel channel, MessageHandler handler, Exception exception) {
        if (exception != null || !(handler instanceof SimpleBrokerMessageHandler)
                || SimpMessageHeaderAccessor.getMessageType(message.getHeaders()) != SimpMessageType.SUBSCRIBE) return;
        var incoming = message.getHeaders();
        String session = SimpMessageHeaderAccessor.getSessionId(incoming);
        String subscription = SimpMessageHeaderAccessor.getSubscriptionId(incoming);
        String destination = SimpMessageHeaderAccessor.getDestination(incoming);
        if (!sessions.markReady(session, subscription, destination)) return;
        try {
            var headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
            headers.setSessionId(session); headers.setSubscriptionId(subscription); headers.setDestination(destination);
            headers.setContentType(MimeTypeUtils.APPLICATION_JSON);
            byte[] payload = ChatEventJson.encode(new ChatEvents.SubscriptionReady(subscription)).getBytes(StandardCharsets.UTF_8);
            // Look up the channel only after startup; injecting it into the configurer creates a bean cycle.
            beans.getBean("clientOutboundChannel", MessageChannel.class).send(MessageBuilder.createMessage(payload, headers.getMessageHeaders()));
        } catch (RuntimeException e) { log.warn("Chat subscription readiness unavailable: {}", e.getClass().getSimpleName()); }
    }
}
