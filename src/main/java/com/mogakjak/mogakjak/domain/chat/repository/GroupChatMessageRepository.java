package com.mogakjak.mogakjak.domain.chat.repository;

import com.mogakjak.mogakjak.domain.chat.entity.GroupChatMessage;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Isolation;

public interface GroupChatMessageRepository extends JpaRepository<GroupChatMessage, UUID> {
    @Query("select distinct m.groupId from GroupChatMessage m where m.senderId = :senderId")
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED, readOnly = true)
    List<UUID> findGroupIdsBySenderId(@Param("senderId") UUID senderId);
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select m from GroupChatMessage m where m.groupId = :groupId and m.senderId = :senderId and m.clientMessageId = :clientId")
    Optional<GroupChatMessage> findRequestForUpdate(@Param("groupId") UUID groupId,
            @Param("senderId") UUID senderId, @Param("clientId") UUID clientId);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select m from GroupChatMessage m where m.groupId = :groupId and m.sequenceNumber = :sequence")
    Optional<GroupChatMessage> findPositionForUpdate(@Param("groupId") UUID groupId, @Param("sequence") long sequence);

    @Query("select m from GroupChatMessage m where m.groupId = :groupId and m.sequenceNumber <= :head order by m.sequenceNumber desc")
    List<GroupChatMessage> findLatest(@Param("groupId") UUID groupId, @Param("head") long head, Pageable pageable);

    @Query("select m from GroupChatMessage m where m.groupId = :groupId and m.sequenceNumber < :before and m.sequenceNumber <= :head order by m.sequenceNumber desc")
    List<GroupChatMessage> findBefore(@Param("groupId") UUID groupId, @Param("before") long before,
                                     @Param("head") long head, Pageable pageable);

    @Query("select m from GroupChatMessage m where m.groupId = :groupId and m.sequenceNumber > :after and m.sequenceNumber <= :head order by m.sequenceNumber asc")
    List<GroupChatMessage> findAfter(@Param("groupId") UUID groupId, @Param("after") long after,
                                    @Param("head") long head, Pageable pageable);

    @Query("select m from GroupChatMessage m where m.groupId = :groupId and m.senderId <> :userId and m.sequenceNumber <= :head order by m.sequenceNumber desc")
    List<GroupChatMessage> findLatestOther(@Param("groupId") UUID groupId, @Param("userId") UUID userId,
                                         @Param("head") long head, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select m from GroupChatMessage m where m.groupId = :groupId and m.senderId <> :userId and m.sequenceNumber <= :head order by m.sequenceNumber desc")
    List<GroupChatMessage> findLatestOtherForUpdate(@Param("groupId") UUID groupId, @Param("userId") UUID userId,
                                                  @Param("head") long head, Pageable pageable);

    @Query("""
            select distinct new com.mogakjak.mogakjak.domain.chat.repository.GroupChatSenderRow(
                m.senderId, u.name, u.imageUrl, u.isDeleted, ug.role)
            from GroupChatMessage m
            left join User u on u.id = m.senderId
            left join UserGroup ug on ug.user.id = m.senderId and ug.group.id = m.groupId
            where m.groupId = :groupId and m.senderId in :senderIds
            """)
    List<GroupChatSenderRow> findSenders(@Param("groupId") UUID groupId, @Param("senderIds") Collection<UUID> senderIds);
}
