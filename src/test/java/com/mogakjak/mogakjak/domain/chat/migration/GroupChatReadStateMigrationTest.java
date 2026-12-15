package com.mogakjak.mogakjak.domain.chat.migration;

import com.mogakjak.mogakjak.domain.chat.realtime.ChatOutbox;
import org.hibernate.cfg.Configuration;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "ISSUE118_SCHEMA_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/issue118_schema\\?.+")
class GroupChatReadStateMigrationTest {
    @Test void legacyNativeEnumAndCanonicalVarcharBothPreservePendingEventsAndAllowNewChannel() throws Exception {
        var url = System.getenv("ISSUE118_SCHEMA_URL");
        try (var connection = DriverManager.getConnection(url, "root", ""); var statement = connection.createStatement()) {
            assertEquals("issue118_schema", connection.getCatalog());
            try {
                apply(statement, "113-group-chat-storage.sql"); apply(statement, "116-group-chat-realtime.sql");
                statement.execute("ALTER TABLE group_chat_outbox MODIFY channel ENUM('MESSAGE','SENDERS_INVALIDATED','ACCESS_REVOKED') NOT NULL");
                statement.executeUpdate("""
                    INSERT INTO group_chat_outbox (id,channel,payload,next_attempt_at,attempts,created_at,updated_at)
                    VALUES (UNHEX(REPEAT('01',16)),'MESSAGE','{}',NOW(6),0,NOW(6),NOW(6))
                    """);
                apply(statement, "118-group-chat-read-state.sql"); apply(statement, "118-group-chat-read-state.sql");
                statement.executeUpdate("""
                    INSERT INTO group_chat_outbox (id,channel,payload,next_attempt_at,attempts,created_at,updated_at)
                    VALUES (UNHEX(REPEAT('02',16)),'READ_STATE','{}',NOW(6),0,NOW(6),NOW(6))
                    """);
                try (var rows = statement.executeQuery("select count(*) from group_chat_outbox")) { assertTrue(rows.next()); assertEquals(2, rows.getInt(1)); }
                try (var rows = statement.executeQuery("select data_type from information_schema.columns where table_schema=database() and table_name='group_chat_outbox' and column_name='channel'")) { assertTrue(rows.next()); assertEquals("varchar", rows.getString(1)); }
                try (var factory = new Configuration().setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy()).addAnnotatedClass(ChatOutbox.class)
                        .setProperty("hibernate.connection.url", url).setProperty("hibernate.connection.username", "root")
                        .setProperty("hibernate.connection.password", "").setProperty("hibernate.hbm2ddl.auto", "validate").buildSessionFactory()) { assertTrue(factory.isOpen()); }
            } finally {
                for (var table : new String[]{"group_chat_outbox", "group_chat_read_state", "group_chat_message", "group_chat_sequence"}) statement.execute("drop table if exists " + table);
            }
        }
    }
    private void apply(Statement statement, String file) throws Exception {
        var sql = Files.readString(Path.of("scripts/sql", file)).replaceAll("(?m)^--.*$", "");
        for (var command : sql.split(";")) if (!command.isBlank()) statement.execute(command);
    }
}
