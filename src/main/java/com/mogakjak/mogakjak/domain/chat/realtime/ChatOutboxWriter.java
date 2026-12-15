package com.mogakjak.mogakjak.domain.chat.realtime;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ChatOutboxWriter {
    private final ChatOutboxRepository repository;
    private final Clock clock;
    public void messageCreated(UUID groupId, UUID messageId) {
        enqueue(ChatEvents.Channel.MESSAGE, new ChatEvents.MessageReference(groupId, messageId));
    }
    public void sendersInvalidated(UUID groupId, List<UUID> userIds) {
        if (!userIds.isEmpty()) enqueue(ChatEvents.Channel.SENDERS_INVALIDATED, new ChatEvents.SendersInvalidated(groupId, userIds));
    }
    public void readStateUpdated(UUID userId, UUID groupId, long position) {
        enqueue(ChatEvents.Channel.READ_STATE, new ChatEvents.DirectedReadState(userId, new ChatEvents.ReadStateUpdated(groupId, position)));
    }
    public void accessRevoked(UUID userId, UUID groupId, ChatEvents.Reason reason) {
        enqueue(ChatEvents.Channel.ACCESS_REVOKED, new ChatEvents.DirectedRevocation(userId, new ChatEvents.AccessRevoked(groupId, reason)));
    }
    private void enqueue(ChatEvents.Channel channel, Object value) {
        repository.save(ChatOutbox.create(channel, ChatEventJson.encode(value), now(clock)));
    }
    static LocalDateTime now(Clock clock) {
        return LocalDateTime.ofInstant(clock.instant(), ZoneId.of("Asia/Seoul")).truncatedTo(ChronoUnit.MICROS);
    }
}
