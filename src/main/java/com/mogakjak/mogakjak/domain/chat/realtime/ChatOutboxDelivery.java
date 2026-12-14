package com.mogakjak.mogakjak.domain.chat.realtime;

import com.mogakjak.mogakjak.domain.chat.controller.dto.GroupChatResponses.*;
import com.mogakjak.mogakjak.domain.chat.repository.GroupChatMessageRepository;
import com.mogakjak.mogakjak.domain.group.repository.GroupRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.Clock;
import java.util.List;

@Slf4j
@Service
public class ChatOutboxDelivery {
    private final ChatOutboxRepository outbox;
    private final GroupChatMessageRepository messages;
    private final GroupRepository groups;
    private final StringRedisTemplate redis;
    private final Clock clock;
    public ChatOutboxDelivery(ChatOutboxRepository outbox, GroupChatMessageRepository messages, GroupRepository groups,
            @Qualifier("chatPubSub") StringRedisTemplate redis, Clock clock) {
        this.outbox = outbox; this.messages = messages; this.groups = groups; this.redis = redis; this.clock = clock;
    }
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public int deliverPending(int batchSize) {
        if (batchSize < 1 || batchSize > 100) throw new IllegalArgumentException("batch size");
        int delivered = 0;
        var now = ChatOutboxWriter.now(clock);
        for (var row : outbox.findDue(now, PageRequest.of(0, batchSize))) {
            try {
                String payload = payload(row);
                if (payload != null) redis.convertAndSend(row.getChannel().redisName(), payload);
                outbox.delete(row); delivered++;
            } catch (RuntimeException e) {
                row.retry(now, e);
                log.warn("Chat publish deferred: outboxId={}, channel={}, attempts={}, error={}", row.getId(), row.getChannel(), row.getAttempts(), e.getClass().getSimpleName());
            }
        }
        return delivered;
    }
    private String payload(ChatOutbox row) {
        if (row.getChannel() != ChatEvents.Channel.MESSAGE) return row.getPayload();
        var reference = ChatEventJson.decode(row.getPayload(), ChatEvents.MessageReference.class);
        var message = messages.findById(reference.messageId()).orElse(null);
        if (message == null || !reference.groupId().equals(message.getGroupId()) || !groups.existsById(reference.groupId())) return null;
        var senders = messages.findSenders(reference.groupId(), List.of(message.getSenderId()));
        if (senders.isEmpty()) return null;
        var dto = Message.from(message, Sender.from(senders.getFirst().toSender()));
        return ChatEventJson.encode(new ChatEvents.MessageCreated(dto));
    }
}
