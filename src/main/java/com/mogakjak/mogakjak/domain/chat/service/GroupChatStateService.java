package com.mogakjak.mogakjak.domain.chat.service;

import com.mogakjak.mogakjak.domain.chat.controller.dto.GroupChatResponses.State;
import com.mogakjak.mogakjak.domain.chat.realtime.ChatOutboxWriter;
import com.mogakjak.mogakjak.domain.chat.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.security.Principal;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
public class GroupChatStateService {
    private final AuthorizedGroupChatService authorized;
    private final ChatOutboxWriter outbox;
    public State state(Principal actor, UUID groupId) { return State.from(groupId, authorized.state(actor, groupId)); }
    public State confirm(Principal actor, UUID groupId, long position) {
        var result = authorized.confirm(actor, groupId, position);
        if (result.changed()) outbox.readStateUpdated(ChatIdentity.httpUser(actor), groupId, result.state().lastReadSequence());
        return State.from(groupId, result.state());
    }
}
