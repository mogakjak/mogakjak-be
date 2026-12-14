package com.mogakjak.mogakjak.domain.chat.realtime;

import java.util.List;
import java.util.UUID;

public final class ChatLifecycleEvents {
    private ChatLifecycleEvents() {}
    public record ProfileChanged(UUID userId) {}
    public record MembershipEnded(UUID groupId, UUID userId, List<UUID> roleUserIds) {}
    public record GroupDeleted(UUID groupId, List<UUID> userIds) {}
    public record AccountDeleted(UUID userId) {}
    public record LoungeLeft(UUID groupId, UUID userId) {}
}
