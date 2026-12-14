package com.mogakjak.mogakjak.domain.chat.repository;

import com.mogakjak.mogakjak.domain.chat.entity.GroupChatSequence;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.Optional;
import java.util.UUID;

public interface GroupChatSequenceRepository extends JpaRepository<GroupChatSequence, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from GroupChatSequence s where s.groupId = :groupId")
    Optional<GroupChatSequence> findForUpdate(@Param("groupId") UUID groupId);
}
