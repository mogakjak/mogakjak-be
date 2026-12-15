package com.mogakjak.mogakjak.domain.chat.realtime;

import com.mogakjak.mogakjak.global.common.BaseSchema;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.time.LocalDateTime;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "group_chat_outbox", indexes = @Index(name = "idx_chat_outbox_due", columnList = "next_attempt_at,created_at,id"))
public class ChatOutbox extends BaseSchema {
    @Enumerated(EnumType.STRING)
    @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 32)
    private ChatEvents.Channel channel;
    @Column(nullable = false, updatable = false, columnDefinition = "longtext CHARACTER SET utf8mb4 COLLATE utf8mb4_bin")
    private String payload;
    @Column(nullable = false)
    private LocalDateTime nextAttemptAt;
    @Column(nullable = false)
    private int attempts;
    @Column(length = 100)
    private String lastErrorType;

    public static ChatOutbox create(ChatEvents.Channel channel, String payload, LocalDateTime now) {
        var row = new ChatOutbox(); row.channel = channel; row.payload = payload; row.nextAttemptAt = now; return row;
    }
    public void retry(LocalDateTime now, RuntimeException error) {
        if (attempts < Integer.MAX_VALUE) attempts++;
        nextAttemptAt = now.plusSeconds(Math.min(60L, 1L << Math.min(attempts - 1, 6)));
        lastErrorType = error.getClass().getSimpleName();
        if (lastErrorType.length() > 100) lastErrorType = lastErrorType.substring(0, 100);
    }
}
