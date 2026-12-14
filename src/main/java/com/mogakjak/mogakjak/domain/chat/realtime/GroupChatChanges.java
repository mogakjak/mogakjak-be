package com.mogakjak.mogakjak.domain.chat.realtime;

import com.mogakjak.mogakjak.domain.chat.repository.GroupChatMessageRepository;
import com.mogakjak.mogakjak.domain.group.repository.GroupRepository;
import com.mogakjak.mogakjak.domain.user.repository.UserGroupRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import java.util.LinkedHashSet;
import java.util.List;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class GroupChatChanges {
    private final ChatOutboxWriter outbox;
    private final GroupChatMessageRepository messages;
    private final UserGroupRepository memberships;
    private final GroupRepository groups;

    @EventListener public void profile(ChatLifecycleEvents.ProfileChanged event) {
        for (var group : messages.findGroupIdsBySenderId(event.userId())) outbox.sendersInvalidated(group, List.of(event.userId()));
    }
    @EventListener public void membership(ChatLifecycleEvents.MembershipEnded event) {
        outbox.sendersInvalidated(event.groupId(), event.roleUserIds().stream().distinct().toList());
        outbox.accessRevoked(event.userId(), event.groupId(), ChatEvents.Reason.MEMBERSHIP_ENDED);
    }
    @EventListener public void group(ChatLifecycleEvents.GroupDeleted event) {
        for (var user : event.userIds().stream().distinct().toList()) outbox.accessRevoked(user, event.groupId(), ChatEvents.Reason.GROUP_DELETED);
    }
    @EventListener public void account(ChatLifecycleEvents.AccountDeleted event) {
        var ids = new LinkedHashSet<>(messages.findGroupIdsBySenderId(event.userId()));
        for (var id : ids) outbox.sendersInvalidated(id, List.of(event.userId()));
        ids.addAll(memberships.findGroupIdsForChatUser(event.userId()));
        groups.findFirstByIsOfficialLoungeTrue().ifPresent(group -> ids.add(group.getId()));
        for (var id : ids) outbox.accessRevoked(event.userId(), id, ChatEvents.Reason.ACCOUNT_DELETED);
    }
    @EventListener public void lounge(ChatLifecycleEvents.LoungeLeft event) {
        outbox.accessRevoked(event.userId(), event.groupId(), ChatEvents.Reason.LOUNGE_LEFT);
    }
}
