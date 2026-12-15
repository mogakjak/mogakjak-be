-- Apply after #116, before deploying #118. Canonical #116 VARCHAR is already compatible.
-- Older Hibernate-created native ENUM columns must accept the new READ_STATE channel.
SET @chat_outbox_channel_sql = (
    SELECT IF(data_type = 'enum',
        'ALTER TABLE group_chat_outbox MODIFY COLUMN channel VARCHAR(32) NOT NULL',
        'SELECT 1')
    FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'group_chat_outbox' AND column_name = 'channel'
);
PREPARE chat_outbox_channel_statement FROM @chat_outbox_channel_sql;
EXECUTE chat_outbox_channel_statement;
DEALLOCATE PREPARE chat_outbox_channel_statement;
