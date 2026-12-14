package com.mogakjak.mogakjak.domain.chat.entity;

import com.mogakjak.mogakjak.global.common.BaseSchema;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.util.UUID;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "group_chat_read_state", uniqueConstraints =
        @UniqueConstraint(name = "uk_group_chat_read_user", columnNames = {"group_id", "user_id"}))
public class GroupChatReadState extends BaseSchema {
    @Column(nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID groupId;
    @Column(nullable = false, updatable = false, columnDefinition = "BINARY(16)")
    private UUID userId;
    @Column(nullable = false)
    private long lastReadSequence;

    public static GroupChatReadState create(UUID groupId, UUID userId, long baseline) {
        GroupChatReadState state = new GroupChatReadState();
        state.groupId = groupId;
        state.userId = userId;
        state.lastReadSequence = baseline;
        return state;
    }

    public void advanceTo(long position) {
        lastReadSequence = Math.max(lastReadSequence, position);
    }

    public void resetOnMembershipJoin(long baseline) {
        lastReadSequence = baseline;
    }
}
