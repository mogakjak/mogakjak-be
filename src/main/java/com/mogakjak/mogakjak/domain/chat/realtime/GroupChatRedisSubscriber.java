package com.mogakjak.mogakjak.domain.chat.realtime;

import com.mogakjak.mogakjak.domain.chat.security.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.*;
import org.springframework.messaging.simp.*;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

@Slf4j
@Component
@RequiredArgsConstructor
public class GroupChatRedisSubscriber implements MessageListener {
    public static final String REVOCATION_CONTROL = "chatServerRevocation";
    private final SimpMessageSendingOperations template;
    private final GroupChatAccessPolicy access;
    private final ChatSocketSessions sessions;

    @Override public void onMessage(Message message, byte[] pattern) {
        try {
            String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
            String payload = new String(message.getBody(), StandardCharsets.UTF_8);
            if (channel.equals(ChatEvents.Channel.MESSAGE.redisName())) {
                var event = ChatEventJson.decode(payload, ChatEvents.MessageCreated.class);
                var value = Objects.requireNonNull(event.message());
                if (!"CHAT_MESSAGE_CREATED".equals(event.type()) || value.groupId() == null || value.id() == null
                        || value.clientMessageId() == null || value.content() == null || value.sentAt() == null
                        || value.sender() == null || Long.parseLong(value.sequence()) < 1) throw new IllegalArgumentException();
                template.convertAndSend("/topic/group/" + value.groupId() + "/chat", event);
            } else if (channel.equals(ChatEvents.Channel.SENDERS_INVALIDATED.redisName())) {
                var event = ChatEventJson.decode(payload, ChatEvents.SendersInvalidated.class);
                if (!"CHAT_SENDERS_INVALIDATED".equals(event.type()) || event.groupId() == null || event.userIds() == null
                        || event.userIds().isEmpty() || event.userIds().size() > 100 || event.userIds().stream().anyMatch(Objects::isNull)) throw new IllegalArgumentException();
                template.convertAndSend("/topic/group/" + event.groupId() + "/chat", event);
            } else if (channel.equals(ChatEvents.Channel.READ_STATE.redisName())) {
                var directed = ChatEventJson.decode(payload, ChatEvents.DirectedReadState.class);
                var event = Objects.requireNonNull(directed.event());
                if (directed.userId() == null || event.groupId() == null || !"CHAT_READ_STATE_UPDATED".equals(event.type())
                        || event.lastReadSequence() == null || !event.lastReadSequence().matches("0|[1-9][0-9]{0,18}")
                        || Long.parseLong(event.lastReadSequence()) < 0) throw new IllegalArgumentException();
                access.requireAccess(directed.userId(), event.groupId());
                template.convertAndSend("/topic/user/" + directed.userId() + "/chat", event);
            } else if (channel.equals(ChatEvents.Channel.ACCESS_REVOKED.redisName())) {
                revoke(ChatEventJson.decode(payload, ChatEvents.DirectedRevocation.class));
            }
        } catch (RuntimeException e) {
            // Never log the payload, deserialization exception text, or message content.
            log.warn("Chat Redis event rejected: {}", e.getClass().getSimpleName());
        }
    }
    private void revoke(ChatEvents.DirectedRevocation directed) {
        var event = Objects.requireNonNull(directed.event());
        if (directed.userId() == null || event.groupId() == null || event.reason() == null || !"CHAT_ACCESS_REVOKED".equals(event.type())) throw new IllegalArgumentException();
        try {
            access.requireAccess(directed.userId(), event.groupId());
            return; // The member may have rejoined while this advisory event was delayed.
        } catch (ChatAccessException denied) {
            if (denied.getStatus().value() == 503) return;
        }
        sessions.revokeGroup(directed.userId(), event.groupId());
        var headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        headers.setHeader(REVOCATION_CONTROL, true); headers.setLeaveMutable(true);
        template.convertAndSend("/topic/user/" + directed.userId() + "/chat", event, headers.getMessageHeaders());
    }
}
