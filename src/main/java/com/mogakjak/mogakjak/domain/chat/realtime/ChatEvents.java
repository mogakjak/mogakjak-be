package com.mogakjak.mogakjak.domain.chat.realtime;

import com.mogakjak.mogakjak.domain.chat.controller.dto.GroupChatResponses.Message;
import java.util.List;
import java.util.UUID;

public final class ChatEvents {
    private ChatEvents() {}
    public enum Channel {
        MESSAGE("group-chat-message"), READ_STATE("group-chat-read-state"), SENDERS_INVALIDATED("group-chat-sender-invalidated"), ACCESS_REVOKED("group-chat-access-revoked");
        private final String redisName;
        Channel(String redisName) { this.redisName = redisName; }
        public String redisName() { return redisName; }
    }
    public enum Reason { MEMBERSHIP_ENDED, LOUNGE_LEFT, GROUP_DELETED, ACCOUNT_DELETED }
    public record MessageReference(UUID groupId, UUID messageId) {}
    public record MessageCreated(String type, Message message) {
        public MessageCreated(Message message) { this("CHAT_MESSAGE_CREATED", message); }
    }
    public record SendersInvalidated(String type, UUID groupId, List<UUID> userIds) {
        public SendersInvalidated(UUID groupId, List<UUID> userIds) { this("CHAT_SENDERS_INVALIDATED", groupId, List.copyOf(userIds)); }
    }
    public record AccessRevoked(String type, UUID groupId, Reason reason) {
        public AccessRevoked(UUID groupId, Reason reason) { this("CHAT_ACCESS_REVOKED", groupId, reason); }
    }
    public record DirectedRevocation(UUID userId, AccessRevoked event) {}
    public record ReadStateUpdated(String type, UUID groupId, String lastReadSequence) {
        public ReadStateUpdated(UUID groupId, long lastReadSequence) { this("CHAT_READ_STATE_UPDATED", groupId, Long.toString(lastReadSequence)); }
    }
    public record DirectedReadState(UUID userId, ReadStateUpdated event) {}
    public record SubscriptionReady(String type, String subscriptionId) {
        public SubscriptionReady(String subscriptionId) { this("CHAT_SUBSCRIPTION_READY", subscriptionId); }
    }
}
