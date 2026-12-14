package com.mogakjak.mogakjak.domain.chat.entity;

import com.mogakjak.mogakjak.global.common.BaseSchema;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "group_chat_message", uniqueConstraints = {
        @UniqueConstraint(name = "uk_group_chat_sequence", columnNames = {"group_id", "sequence_number"}),
        @UniqueConstraint(name = "uk_group_chat_request", columnNames = {"group_id", "sender_id", "client_message_id"})
}, indexes = {
        @Index(name = "idx_group_chat_sender_sequence", columnList = "group_id,sender_id,sequence_number"),
        @Index(name = "idx_group_chat_sender_group", columnList = "sender_id,group_id")
})
public class GroupChatMessage extends BaseSchema {
    // Scalar IDs deliberately survive membership removal and physical group deletion.
    @Column(nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID groupId;
    @Column(nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID senderId;
    @Column(nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID clientMessageId;
    @Column(nullable = false, updatable = false)
    private long sequenceNumber;
    @Column(nullable = false, updatable = false, columnDefinition = "varchar(2000) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin")
    private String content;
    @Column(nullable = false, updatable = false)
    private LocalDateTime sentAt;

    public static GroupChatMessage create(UUID groupId, UUID senderId, UUID clientMessageId,
                                          long sequence, String content, LocalDateTime sentAt) {
        GroupChatMessage message = new GroupChatMessage();
        message.groupId = groupId;
        message.senderId = senderId;
        message.clientMessageId = clientMessageId;
        message.sequenceNumber = sequence;
        message.content = content;
        message.sentAt = sentAt;
        return message;
    }
}
