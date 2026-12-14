-- Apply after #113 and before deploying #116. Existing message rows are preserved.
CREATE TABLE IF NOT EXISTS group_chat_outbox (
    id BINARY(16) NOT NULL,
    channel VARCHAR(32) NOT NULL,
    payload LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    next_attempt_at DATETIME(6) NOT NULL,
    attempts INT NOT NULL,
    last_error_type VARCHAR(100) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    INDEX idx_chat_outbox_due (next_attempt_at, created_at, id),
    CONSTRAINT ck_chat_outbox_attempts CHECK (attempts >= 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;

SET @chat_sender_index_sql = (
    SELECT IF(COUNT(*) = 0,
        'ALTER TABLE group_chat_message ADD INDEX idx_group_chat_sender_group (sender_id, group_id)',
        'SELECT 1')
    FROM information_schema.statistics
    WHERE table_schema = DATABASE() AND table_name = 'group_chat_message'
      AND index_name = 'idx_group_chat_sender_group'
);
PREPARE chat_sender_index_statement FROM @chat_sender_index_sql;
EXECUTE chat_sender_index_statement;
DEALLOCATE PREPARE chat_sender_index_statement;

SELECT table_name, index_name, seq_in_index, column_name FROM information_schema.statistics
WHERE table_schema = DATABASE()
  AND table_name IN ('group_chat_outbox', 'group_chat_message')
  AND index_name IN ('idx_chat_outbox_due', 'idx_group_chat_sender_group');
