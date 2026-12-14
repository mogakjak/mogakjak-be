package com.mogakjak.mogakjak.domain.chat.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.util.UUID;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "group_chat_sequence")
public class GroupChatSequence {
    @Id
    @Column(columnDefinition = "BINARY(16)")
    private UUID groupId;
    @Column(nullable = false)
    private long lastSequence;

    public static GroupChatSequence create(UUID groupId) {
        GroupChatSequence sequence = new GroupChatSequence();
        sequence.groupId = groupId;
        return sequence;
    }

    public long next() {
        lastSequence = Math.incrementExact(lastSequence);
        return lastSequence;
    }
}
