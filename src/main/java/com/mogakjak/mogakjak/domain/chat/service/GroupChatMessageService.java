package com.mogakjak.mogakjak.domain.chat.service;

import com.mogakjak.mogakjak.domain.chat.controller.dto.GroupChatResponses.*;
import com.mogakjak.mogakjak.domain.chat.security.*;
import com.mogakjak.mogakjak.domain.chat.realtime.ChatOutboxWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.security.Principal;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional
public class GroupChatMessageService {
    private final AuthorizedGroupChatService authorized;
    private final ChatOutboxWriter outbox;

    public SendResult send(Principal actor, UUID groupId, UUID clientId, String content) {
        var stored = authorized.append(actor, groupId, clientId, content);
        var sender = authorized.senders(actor, groupId, List.of(stored.message().getSenderId())).getFirst();
        if (stored.created()) outbox.messageCreated(groupId, stored.message().getId());
        return new SendResult(Message.from(stored.message(), Sender.from(sender)), stored.created());
    }
    public Page history(Principal actor, UUID groupId, Long before, Long after, Long snapshot, int limit) {
        var page = authorized.page(actor, groupId, before, after, snapshot, limit);
        var ids = page.items().stream().map(m -> m.getSenderId()).distinct().toList();
        Map<UUID, Sender> senders = ids.isEmpty() ? Map.of() : authorized.senders(actor, groupId, ids).stream()
                .map(Sender::from).collect(Collectors.toMap(Sender::userId, Function.identity()));
        var items = page.items().stream().map(m -> Message.from(m, senders.get(m.getSenderId()))).toList();
        return new Page(items, page.hasMore(), text(page.nextBeforeSequence()), text(page.nextAfterSequence()), Long.toString(page.snapshotSequence()));
    }
    public Senders senders(Principal actor, UUID groupId, List<UUID> ids) {
        try { return new Senders(authorized.senders(actor, groupId, ids).stream().map(Sender::from).toList()); }
        catch (IllegalArgumentException e) { throw ChatAccessException.invalidSender(); }
    }
    private String text(Long sequence) { return sequence == null ? null : sequence.toString(); }
}
