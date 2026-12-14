package com.mogakjak.mogakjak.domain.chat.security;

import com.mogakjak.mogakjak.domain.group.repository.GroupRepository;
import com.mogakjak.mogakjak.domain.lounge.service.OfficialLoungePresenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class GroupChatAccessPolicy {
    private final JdbcTemplate jdbc;
    private final GroupRepository groups;
    private final OfficialLoungePresenceService loungePresence;

    // Separate READ COMMITTED transactions prevent an old caller/worker snapshot authorizing revoked access.
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public void requireAccount(UUID userId, boolean requireAgreements) {
        try { checkAccount(userId, requireAgreements, false); }
        catch (DataAccessException e) { throw ChatAccessException.unavailable(); }
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public void requireAccess(UUID userId, UUID groupId) {
        try {
            checkAccount(userId, true, false);
            checkGroup(userId, groupId, false);
        } catch (DataAccessException e) { throw ChatAccessException.unavailable(); }
    }

    /** Must be called within the facade's transaction, which retains these locks through storage commit. */
    @Transactional
    public void requireLockedAccess(UUID userId, UUID groupId) {
        try {
            groups.findByIdForUpdate(groupId).orElseThrow(ChatAccessException::groupNotFound);
            checkAccount(userId, true, true);
            checkGroup(userId, groupId, true);
        } catch (DataAccessException e) { throw ChatAccessException.unavailable(); }
    }

    private void checkAccount(UUID userId, boolean agreements, boolean lock) {
        if (userId == null) throw ChatAccessException.unauthenticated();
        var accounts = jdbc.query("select is_deleted, terms_agreed, privacy_agreed from user where id=?" + (lock ? " for share" : ""),
                (rs, index) -> new Account(rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3)), ChatIdentity.bytes(userId));
        if (accounts.isEmpty() || accounts.getFirst().deleted) throw ChatAccessException.unauthenticated();
        if (agreements && (!accounts.getFirst().terms || !accounts.getFirst().privacy)) throw ChatAccessException.forbidden();
    }

    private void checkGroup(UUID userId, UUID groupId, boolean lock) {
        if (groupId == null) throw ChatAccessException.invalidRequest();
        var result = jdbc.query("select is_official_lounge from mogak_groups where id=?" + (lock ? " for share" : ""),
                (rs, index) -> rs.getBoolean(1), ChatIdentity.bytes(groupId));
        if (result.isEmpty()) throw ChatAccessException.groupNotFound();
        if (result.getFirst()) {
            if (!loungePresence.contains(userId)) throw ChatAccessException.forbidden();
        } else {
            var memberships = jdbc.query("select id from user_group where user_id=? and group_id=?" + (lock ? " for share" : ""),
                    (rs, index) -> rs.getBytes(1), ChatIdentity.bytes(userId), ChatIdentity.bytes(groupId));
            if (memberships.isEmpty()) throw ChatAccessException.forbidden();
        }
    }

    private record Account(boolean deleted, boolean terms, boolean privacy) {}
}
