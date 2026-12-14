package com.mogakjak.mogakjak.domain.chat.realtime;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public interface ChatOutboxRepository extends JpaRepository<ChatOutbox, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select o from ChatOutbox o where o.nextAttemptAt <= :now order by o.nextAttemptAt, o.createdAt, o.id")
    List<ChatOutbox> findDue(@Param("now") LocalDateTime now, Pageable size);
}
