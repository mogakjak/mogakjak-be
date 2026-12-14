package com.mogakjak.mogakjak.domain.chat.repository;

import com.mogakjak.mogakjak.domain.user.entity.GroupRole;
import java.util.UUID;

public record GroupChatSenderRow(UUID userId, String name, String imageUrl, Boolean deleted, GroupRole role) {
    public Sender toSender() {
        boolean withdrawn = deleted == null || deleted;
        return new Sender(userId, withdrawn ? "탈퇴한 사용자" : name,
                withdrawn ? null : imageUrl, withdrawn ? null : role, withdrawn);
    }

    public record Sender(UUID userId, String nickname, String profileUrl, GroupRole groupRole, boolean isDeleted) {}
}
