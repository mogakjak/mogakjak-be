package com.mogakjak.mogakjak.domain.chat.repository;

import com.mogakjak.mogakjak.domain.chat.entity.GroupChatReadState;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.Optional;
import java.util.UUID;

public interface GroupChatReadStateRepository extends JpaRepository<GroupChatReadState, UUID> {
    Optional<GroupChatReadState> findByGroupIdAndUserId(UUID groupId, UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from GroupChatReadState s where s.groupId = :groupId and s.userId = :userId")
    Optional<GroupChatReadState> findForUpdate(@Param("groupId") UUID groupId, @Param("userId") UUID userId);
}
