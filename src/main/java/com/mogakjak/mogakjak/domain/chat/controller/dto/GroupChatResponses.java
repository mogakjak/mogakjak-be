package com.mogakjak.mogakjak.domain.chat.controller.dto;

import com.fasterxml.jackson.annotation.*;
import com.mogakjak.mogakjak.domain.chat.entity.GroupChatMessage;
import com.mogakjak.mogakjak.domain.chat.repository.GroupChatSenderRow;
import com.mogakjak.mogakjak.domain.user.entity.GroupRole;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

public final class GroupChatResponses {
    private GroupChatResponses() {}
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Sender(UUID userId, String nickname, String profileUrl, GroupRole groupRole,
                         @JsonProperty("isDeleted") boolean isDeleted) {
        public static Sender from(GroupChatSenderRow.Sender source) {
            return new Sender(source.userId(), source.nickname(), source.profileUrl(), source.groupRole(), source.isDeleted());
        }
    }
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Message(UUID id, UUID groupId, String sequence, UUID clientMessageId, String content,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime sentAt, Sender sender) {
        public static Message from(GroupChatMessage message, Sender sender) {
            return new Message(message.getId(), message.getGroupId(), Long.toString(message.getSequenceNumber()),
                    message.getClientMessageId(), message.getContent(), message.getSentAt().atOffset(ZoneOffset.ofHours(9)), sender);
        }
    }
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Page(List<Message> items, boolean hasMore, String nextBeforeSequence, String nextAfterSequence, String snapshotSequence) {}
    public record State(UUID groupId, String lastReadSequence, String latestSequence, String latestOtherSequence, boolean hasNew) {
        public static State from(UUID groupId, com.mogakjak.mogakjak.domain.chat.service.GroupChatStorageService.ReadSnapshot state) {
            return new State(groupId, Long.toString(state.lastReadSequence()), Long.toString(state.latestSequence()),
                    Long.toString(state.latestOtherSequence()), state.hasNew());
        }
    }
    public record SendResult(Message message, boolean created) {}
    public record Senders(List<Sender> items) {}
}
