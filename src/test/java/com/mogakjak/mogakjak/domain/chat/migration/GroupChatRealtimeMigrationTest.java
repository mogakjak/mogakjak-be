package com.mogakjak.mogakjak.domain.chat.migration;

import com.mogakjak.mogakjak.domain.chat.entity.GroupChatMessage;
import com.mogakjak.mogakjak.domain.chat.realtime.ChatOutbox;
import org.hibernate.cfg.Configuration;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "ISSUE116_SCHEMA_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/issue116_schema\\?.+")
class GroupChatRealtimeMigrationTest {
    @Test void migrationCanBeRepeatedAndPreservesMessagesAndPendingEvents() throws Exception {
        String url = System.getenv("ISSUE116_SCHEMA_URL");
        try (var connection = DriverManager.getConnection(url, "root", ""); var statement = connection.createStatement()) {
            assertEquals("issue116_schema", connection.getCatalog());
            try {
                apply(statement, "113-group-chat-storage.sql");
                statement.executeUpdate("""
                    INSERT INTO group_chat_message (id,group_id,sender_id,client_message_id,sequence_number,content,sent_at,created_at,updated_at)
                    VALUES (UNHEX(REPEAT('01',16)),UNHEX(REPEAT('02',16)),UNHEX(REPEAT('03',16)),UNHEX(REPEAT('04',16)),1,'preserved',NOW(6),NOW(6),NOW(6))
                    """);
                apply(statement, "116-group-chat-realtime.sql");
                statement.executeUpdate("""
                    INSERT INTO group_chat_outbox (id,channel,payload,next_attempt_at,attempts,created_at,updated_at)
                    VALUES (UNHEX(REPEAT('05',16)),'MESSAGE','{}',NOW(6),0,NOW(6),NOW(6))
                    """);
                apply(statement, "116-group-chat-realtime.sql");
                try (var rows = statement.executeQuery("select content from group_chat_message")) { assertTrue(rows.next()); assertEquals("preserved", rows.getString(1)); }
                try (var rows = statement.executeQuery("select count(*) from group_chat_outbox")) { assertTrue(rows.next()); assertEquals(1, rows.getInt(1)); }
                try (var rows = statement.executeQuery("select count(*) from information_schema.statistics where table_schema=database() and index_name='idx_group_chat_sender_group'")) {
                    assertTrue(rows.next()); assertEquals(2, rows.getInt(1));
                }
                try (var factory = new Configuration().setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                        .addAnnotatedClass(ChatOutbox.class).addAnnotatedClass(GroupChatMessage.class)
                        .setProperty("hibernate.connection.url", url).setProperty("hibernate.connection.username", "root")
                        .setProperty("hibernate.connection.password", "").setProperty("hibernate.hbm2ddl.auto", "validate").buildSessionFactory()) {
                    assertTrue(factory.isOpen());
                }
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
