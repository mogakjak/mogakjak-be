package com.mogakjak.mogakjak.domain.chat.service;

import com.mogakjak.mogakjak.domain.chat.entity.*;
import com.mogakjak.mogakjak.domain.chat.repository.*;
import com.mogakjak.mogakjak.domain.group.repository.GroupRepository;
import com.mogakjak.mogakjak.domain.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static com.mogakjak.mogakjak.domain.chat.service.GroupChatStorageException.Reason.*;

/** Internal persistence boundary. Callers must authorize access before using it (#114). */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class GroupChatStorageService {
    private final GroupRepository groups;
    private final UserRepository users;
    private final GroupChatSequenceRepository sequences;
    private final GroupChatMessageRepository messages;
    private final GroupChatReadStateRepository readStates;
    private final Clock clock;
    private final EntityManager entityManager;

    @Transactional
    public StoredMessage append(UUID groupId, UUID senderId, UUID clientMessageId, String content) {
        Objects.requireNonNull(clientMessageId, "clientMessageId");
        validateContent(content);
        lockGroup(groupId);
        var sender = users.findById(senderId).orElseThrow(() -> new GroupChatStorageException(SENDER_NOT_FOUND));
        if (Boolean.TRUE.equals(sender.getIsDeleted())) throw new GroupChatStorageException(SENDER_NOT_FOUND);
        // Current reads also see writers that committed after the caller's earlier RR snapshot.
        var previous = messages.findRequestForUpdate(groupId, senderId, clientMessageId);
        if (previous.isPresent()) {
            if (!previous.get().getContent().equals(content)) throw new GroupChatStorageException(IDEMPOTENCY_CONFLICT);
            return new StoredMessage(previous.get(), false);
        }
        long next = lockedSequence(groupId).next();
        var message = GroupChatMessage.create(groupId, senderId, clientMessageId, next, content,
                LocalDateTime.ofInstant(clock.instant(), ZoneId.of("Asia/Seoul")).truncatedTo(ChronoUnit.MICROS));
        return new StoredMessage(messages.saveAndFlush(message), true);
    }

    /** Invoke BEFORE inserting a new ordinary membership, in that membership's transaction. */
    @Transactional
    public long resetReadStateOnJoin(UUID groupId, UUID userId) {
        return initializeReadState(groupId, userId, true);
    }

    /** Lounge presence is transient; its first-use read baseline is durable. */
    @Transactional
    public long initializeReadStateIfAbsent(UUID groupId, UUID userId) {
        return initializeReadState(groupId, userId, false);
    }

    private long initializeReadState(UUID groupId, UUID userId, boolean reset) {
        lockGroup(groupId);
        long head = lockedSequence(groupId).getLastSequence();
        var state = lockedReadState(groupId, userId).orElseGet(() ->
                readStates.save(GroupChatReadState.create(groupId, userId, head)));
        if (reset) state.resetOnMembershipJoin(head);
        return state.getLastReadSequence();
    }

    @Transactional
    public ReadSnapshot advanceReadPosition(UUID groupId, UUID userId, long position) {
        return confirmReadPosition(groupId, userId, position).state();
    }

    @Transactional
    public ReadSnapshot currentReadSnapshot(UUID groupId, UUID userId) {
        return confirmReadPosition(groupId, userId, 0).state();
    }

    @Transactional
    public ReadConfirmation confirmReadPosition(UUID groupId, UUID userId, long position) {
        lockGroup(groupId);
        long head = lockedSequence(groupId).getLastSequence();
        if (position < 0 || position > head || (position > 0 && messages.findPositionForUpdate(groupId, position).isEmpty())) {
            throw new GroupChatStorageException(INVALID_READ_POSITION);
        }
        var state = lockedReadState(groupId, userId).orElseGet(() ->
                readStates.save(GroupChatReadState.create(groupId, userId, 0)));
        long previous = state.getLastReadSequence();
        state.advanceTo(position);
        var others = messages.findLatestOtherForUpdate(groupId, userId, head, PageRequest.of(0, 1));
        return new ReadConfirmation(new ReadSnapshot(state.getLastReadSequence(), head,
                others.isEmpty() ? 0 : others.getFirst().getSequenceNumber()), state.getLastReadSequence() > previous);
    }

    public ReadSnapshot readSnapshot(UUID groupId, UUID userId) {
        long head = snapshotSequence(groupId);
        long read = readStates.findByGroupIdAndUserId(groupId, userId)
                .map(GroupChatReadState::getLastReadSequence).orElse(0L);
        var others = messages.findLatestOther(groupId, userId, head, PageRequest.of(0, 1));
        return new ReadSnapshot(read, head, others.isEmpty() ? 0 : others.getFirst().getSequenceNumber());
    }

    public long snapshotSequence(UUID groupId) {
        return sequences.findById(groupId).map(GroupChatSequence::getLastSequence).orElse(0L);
    }

    public MessagePage page(UUID groupId, Long before, Long after, Long snapshot, int limit) {
        long head = snapshotSequence(groupId);
        if (limit < 1 || limit > 100 || (before != null && after != null) || (snapshot != null && after == null)
                || (before != null && (before < 1 || (before > head && before - head > 1)))
                || (after != null && (after < 0 || after > head))
                || (snapshot != null && (snapshot < after || snapshot > head))) {
            throw new GroupChatStorageException(INVALID_CURSOR);
        }
        long upper = snapshot == null ? head : snapshot;
        var size = PageRequest.of(0, limit + 1);
        var rows = after != null ? messages.findAfter(groupId, after, upper, size)
                : before != null ? messages.findBefore(groupId, before, upper, size)
                : messages.findLatest(groupId, upper, size);
        boolean more = rows.size() > limit;
        var items = new ArrayList<>(rows.subList(0, Math.min(limit, rows.size())));
        if (after == null) Collections.reverse(items);
        Long nextBefore = more && after == null ? items.getFirst().getSequenceNumber() : null;
        Long nextAfter = more && after != null ? items.getLast().getSequenceNumber() : null;
        return new MessagePage(List.copyOf(items), more, nextBefore, nextAfter, upper);
    }

    public List<GroupChatSenderRow.Sender> senders(UUID groupId, Collection<UUID> senderIds) {
        if (senderIds == null || senderIds.isEmpty() || senderIds.size() > 100 || senderIds.stream().anyMatch(Objects::isNull)
                || new HashSet<>(senderIds).size() != senderIds.size()) throw new IllegalArgumentException("senderIds");
        var rows = messages.findSenders(groupId, senderIds);
        if (rows.size() != senderIds.size()) throw new IllegalArgumentException("senderIds must belong to this group's messages");
        return rows.stream().map(GroupChatSenderRow::toSender).toList();
    }

    private void lockGroup(UUID groupId) {
        groups.findByIdForUpdate(groupId).orElseThrow(() -> new GroupChatStorageException(GROUP_NOT_FOUND));
    }

    private GroupChatSequence lockedSequence(UUID groupId) {
        var existing = sequences.findForUpdate(groupId);
        if (existing.isPresent()) {
            entityManager.refresh(existing.get(), LockModeType.PESSIMISTIC_WRITE);
            return existing.get();
        }
        return sequences.saveAndFlush(GroupChatSequence.create(groupId));
    }

    private Optional<GroupChatReadState> lockedReadState(UUID groupId, UUID userId) {
        var existing = readStates.findForUpdate(groupId, userId);
        existing.ifPresent(state -> entityManager.refresh(state, LockModeType.PESSIMISTIC_WRITE));
        return existing;
    }

    static void validateContent(String content) {
        if (content == null || content.isEmpty()) throw new GroupChatStorageException(EMPTY_CONTENT);
        if (content.codePointCount(0, content.length()) > 2000) throw new GroupChatStorageException(CONTENT_TOO_LONG);
        boolean visible = false;
        for (int index = 0; index < content.length();) {
            int cp = content.codePointAt(index);
            if (cp >= 0xD800 && cp <= 0xDFFF) throw new GroupChatStorageException(INVALID_CONTENT);
            boolean blank = (cp >= 0x0009 && cp <= 0x000D) || cp == 0x0020 || cp == 0x0085 || cp == 0x00A0
                    || cp == 0x1680 || (cp >= 0x2000 && cp <= 0x200A) || cp == 0x2028 || cp == 0x2029
                    || cp == 0x202F || cp == 0x205F || cp == 0x3000 || cp == 0x200B || cp == 0xFEFF;
            visible |= !blank;
            index += Character.charCount(cp);
        }
        if (!visible) throw new GroupChatStorageException(EMPTY_CONTENT);
    }

    public record StoredMessage(GroupChatMessage message, boolean created) {}
    public record ReadConfirmation(ReadSnapshot state, boolean changed) {}
    public record ReadSnapshot(long lastReadSequence, long latestSequence, long latestOtherSequence) {
        public boolean hasNew() { return latestOtherSequence > lastReadSequence; }
    }
    public record MessagePage(List<GroupChatMessage> items, boolean hasMore, Long nextBeforeSequence,
                              Long nextAfterSequence, long snapshotSequence) {}
}
