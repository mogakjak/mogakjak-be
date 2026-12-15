package com.mogakjak.mogakjak.domain.chat.security;

import com.mogakjak.mogakjak.domain.chat.repository.GroupChatSenderRow;
import com.mogakjak.mogakjak.domain.chat.service.GroupChatStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.security.Principal;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** HTTP controllers use this facade, never caller-supplied sender/user IDs. */
@Service
@RequiredArgsConstructor
@Transactional
public class AuthorizedGroupChatService {
    private final GroupChatAccessPolicy access;
    private final GroupChatStorageService storage;
    private final com.mogakjak.mogakjak.domain.group.repository.GroupRepository groups;

    public GroupChatStorageService.StoredMessage append(Principal principal, UUID groupId, UUID clientId, String content) {
        var userId = authorize(principal, groupId);
        return storage.append(groupId, userId, clientId, content);
    }
    public GroupChatStorageService.MessagePage page(Principal principal, UUID groupId, Long before, Long after, Long snapshot, int limit) {
        authorize(principal, groupId);
        return storage.page(groupId, before, after, snapshot, limit);
    }
    public GroupChatStorageService.ReadSnapshot state(Principal principal, UUID groupId) {
        return storage.currentReadSnapshot(groupId, authorize(principal, groupId));
    }
    public GroupChatStorageService.ReadSnapshot advance(Principal principal, UUID groupId, long position) {
        return storage.advanceReadPosition(groupId, authorize(principal, groupId), position);
    }
    public GroupChatStorageService.ReadConfirmation confirm(Principal principal, UUID groupId, long position) {
        return storage.confirmReadPosition(groupId, authorize(principal, groupId), position);
    }
    public List<GroupChatSenderRow.Sender> senders(Principal principal, UUID groupId, Collection<UUID> senderIds) {
        authorize(principal, groupId);
        return storage.senders(groupId, senderIds);
    }
    private UUID authorize(Principal principal, UUID groupId) {
        var userId = ChatIdentity.httpUser(principal);
        access.requireLockedAccess(userId, groupId);
        if (Boolean.TRUE.equals(groups.findById(groupId).orElseThrow(ChatAccessException::groupNotFound).getIsOfficialLounge())) {
            storage.initializeReadStateIfAbsent(groupId, userId);
        }
        return userId;
    }
}
