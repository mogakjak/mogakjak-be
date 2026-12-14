package com.mogakjak.mogakjak.domain.chat.migration;

import com.mogakjak.mogakjak.domain.chat.entity.*;
import org.hibernate.cfg.Configuration;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "ISSUE113_SCHEMA_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/issue113_schema\\?.+")
class GroupChatStorageMigrationTest {
    @Test
    void additiveSqlIsRepeatablePreservesLegacyAndMatchesJpaMappings() throws Exception {
        String url = System.getenv("ISSUE113_SCHEMA_URL");
        try (Connection connection = DriverManager.getConnection(url, "root", "");
             Statement statement = connection.createStatement()) {
            assertEquals("issue113_schema", connection.getCatalog());
            statement.execute("CREATE TABLE chat_message (id INT PRIMARY KEY, content VARCHAR(500) NOT NULL)");
            try {
                statement.executeUpdate("INSERT INTO chat_message VALUES (1, 'legacy preserved')");
                apply(statement);
                statement.executeUpdate("""
                        INSERT INTO group_chat_sequence VALUES (UNHEX(REPEAT('02',16)), 1)
                        """);
                statement.executeUpdate("""
                        INSERT INTO group_chat_message
                        (id, group_id, sender_id, client_message_id, sequence_number, content, sent_at, created_at, updated_at)
                        VALUES (UNHEX(REPEAT('01',16)), UNHEX(REPEAT('02',16)), UNHEX(REPEAT('03',16)),
                          UNHEX(REPEAT('04',16)), 1, 'original', NOW(6), NOW(6), NOW(6))
                        """);
                apply(statement);
                try (ResultSet rows = statement.executeQuery("SELECT content FROM chat_message WHERE id=1")) {
                    assertTrue(rows.next()); assertEquals("legacy preserved", rows.getString(1));
                }
                try (ResultSet rows = statement.executeQuery("SELECT content FROM group_chat_message")) {
                    assertTrue(rows.next()); assertEquals("original", rows.getString(1)); assertFalse(rows.next());
                }
                assertThrows(SQLException.class, () -> statement.executeUpdate("""
                        INSERT INTO group_chat_message
                        (id, group_id, sender_id, client_message_id, sequence_number, content, sent_at, created_at, updated_at)
                        VALUES (UNHEX(REPEAT('05',16)), UNHEX(REPEAT('02',16)), UNHEX(REPEAT('03',16)),
                          UNHEX(REPEAT('06',16)), 1, 'duplicate sequence', NOW(6), NOW(6), NOW(6))
                        """));
                assertThrows(SQLException.class, () -> statement.executeUpdate("""
                        INSERT INTO group_chat_message
                        (id, group_id, sender_id, client_message_id, sequence_number, content, sent_at, created_at, updated_at)
                        VALUES (UNHEX(REPEAT('05',16)), UNHEX(REPEAT('02',16)), UNHEX(REPEAT('03',16)),
                          UNHEX(REPEAT('04',16)), 2, 'duplicate request', NOW(6), NOW(6), NOW(6))
                        """));
                try (PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO group_chat_message
                        (id, group_id, sender_id, client_message_id, sequence_number, content, sent_at, created_at, updated_at)
                        VALUES (UNHEX(REPEAT('05',16)), UNHEX(REPEAT('02',16)), UNHEX(REPEAT('03',16)),
                          UNHEX(REPEAT('06',16)), 2, ?, NOW(6), NOW(6), NOW(6))
                        """)) {
                    insert.setString(1, "😀".repeat(2000));
                    assertEquals(1, insert.executeUpdate());
                }
                try (ResultSet rows = statement.executeQuery("SELECT CHAR_LENGTH(content), OCTET_LENGTH(content) FROM group_chat_message WHERE sequence_number=2")) {
                    assertTrue(rows.next()); assertEquals(2000, rows.getInt(1)); assertEquals(8000, rows.getInt(2));
                }
                statement.executeUpdate("""
                        INSERT INTO group_chat_read_state
                        (id, group_id, user_id, last_read_sequence, created_at, updated_at)
                        VALUES (UNHEX(REPEAT('07',16)), UNHEX(REPEAT('02',16)), UNHEX(REPEAT('03',16)), 1, NOW(6), NOW(6))
                        """);
                assertThrows(SQLException.class, () -> statement.executeUpdate("""
                        INSERT INTO group_chat_read_state
                        (id, group_id, user_id, last_read_sequence, created_at, updated_at)
                        VALUES (UNHEX(REPEAT('08',16)), UNHEX(REPEAT('02',16)), UNHEX(REPEAT('03',16)), 2, NOW(6), NOW(6))
                        """));
                try (var factory = new Configuration()
                        .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                        .addAnnotatedClass(GroupChatMessage.class)
                        .addAnnotatedClass(GroupChatReadState.class)
                        .addAnnotatedClass(GroupChatSequence.class)
                        .setProperty("hibernate.connection.url", url)
                        .setProperty("hibernate.connection.username", "root")
                        .setProperty("hibernate.connection.password", "")
                        .setProperty("hibernate.hbm2ddl.auto", "validate")
                        .buildSessionFactory()) {
                    assertTrue(factory.isOpen());
                }
            } finally {
                statement.execute("DROP TABLE IF EXISTS group_chat_read_state");
                statement.execute("DROP TABLE IF EXISTS group_chat_message");
                statement.execute("DROP TABLE IF EXISTS group_chat_sequence");
                statement.execute("DROP TABLE chat_message");
            }
        }
    }

    private void apply(Statement statement) throws Exception {
        String sql = Files.readString(Path.of("scripts/sql/113-group-chat-storage.sql")).replaceAll("(?m)^--.*$", "");
        for (String command : sql.split(";")) if (!command.isBlank()) statement.execute(command);
    }
}
