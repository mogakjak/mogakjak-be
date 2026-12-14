-- MySQL 8.0.16+ / 8.4. Additive migration; existing chat_* data is untouched.
-- Apply before deploying #113. No group/user FKs: group deletion must not be blocked.
CREATE TABLE IF NOT EXISTS group_chat_sequence (
    group_id BINARY(16) NOT NULL,
    last_sequence BIGINT NOT NULL,
    PRIMARY KEY (group_id),
    CONSTRAINT ck_group_chat_head CHECK (last_sequence >= 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE IF NOT EXISTS group_chat_message (
    id BINARY(16) NOT NULL,
    group_id BINARY(16) NOT NULL,
    sender_id BINARY(16) NOT NULL,
    client_message_id BINARY(16) NOT NULL,
    sequence_number BIGINT NOT NULL,
    content VARCHAR(2000) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    sent_at DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_group_chat_sequence UNIQUE (group_id, sequence_number),
    CONSTRAINT uk_group_chat_request UNIQUE (group_id, sender_id, client_message_id),
    INDEX idx_group_chat_sender_sequence (group_id, sender_id, sequence_number),
    CONSTRAINT ck_group_chat_position CHECK (sequence_number > 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

CREATE TABLE IF NOT EXISTS group_chat_read_state (
    id BINARY(16) NOT NULL,
    group_id BINARY(16) NOT NULL,
    user_id BINARY(16) NOT NULL,
    last_read_sequence BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_group_chat_read_user UNIQUE (group_id, user_id),
    CONSTRAINT ck_group_chat_read_position CHECK (last_read_sequence >= 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

-- Verify all three tables and index definitions after applying.
SELECT table_name, engine, table_collation FROM information_schema.tables
WHERE table_schema = DATABASE()
  AND table_name IN ('group_chat_sequence', 'group_chat_message', 'group_chat_read_state');
