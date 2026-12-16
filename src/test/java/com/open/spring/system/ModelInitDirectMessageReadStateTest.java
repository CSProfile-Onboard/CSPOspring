package com.open.spring.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Runs the startup step against a real in-memory SQLite database. */
class ModelInitDirectMessageReadStateTest {

    private SingleConnectionDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        dataSource = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        jdbc = new JdbcTemplate(dataSource);
        // The table as a database made before "Seen" times has it: no last_read_at.
        jdbc.execute("CREATE TABLE direct_message_read_state (id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "conversation_id BIGINT, person_id BIGINT, last_read_message_id BIGINT, "
                + "UNIQUE (conversation_id, person_id))");
        jdbc.update("INSERT INTO direct_message_read_state (conversation_id, person_id, last_read_message_id) "
                + "VALUES (1, 2, 7)");
    }

    @AfterEach
    void tearDown() {
        dataSource.destroy();
    }

    private void runStartupStep() {
        jdbc.execute((java.sql.Connection connection) -> {
            try (java.sql.Statement statement = connection.createStatement()) {
                ModelInit.addDirectMessageReadStateColumns(statement);
            }
            return null;
        });
    }

    private List<String> columns() {
        return jdbc.queryForList("SELECT name FROM pragma_table_info('direct_message_read_state')", String.class);
    }

    @Test
    void addsTheColumnToATableMadeBeforeItAndKeepsTheExistingRows() {
        runStartupStep();

        assertEquals(List.of("id", "conversation_id", "person_id", "last_read_message_id", "last_read_at"), columns());
        assertEquals(7L, jdbc.queryForObject(
                "SELECT last_read_message_id FROM direct_message_read_state WHERE person_id = 2", Long.class));
        assertNull(jdbc.queryForObject(
                "SELECT last_read_at FROM direct_message_read_state WHERE person_id = 2", String.class));
    }

    @Test
    void runsAgainOnEveryStartupWithoutChangingAnything() {
        runStartupStep();
        runStartupStep();

        assertEquals(5, columns().size());
    }

    @Test
    void theColumnCanBeWrittenAndReadBack() {
        runStartupStep();
        jdbc.update("UPDATE direct_message_read_state SET last_read_at = ? WHERE person_id = 2", "2026-11-26T19:42:00Z");

        assertEquals("2026-11-26T19:42:00Z", jdbc.queryForObject(
                "SELECT last_read_at FROM direct_message_read_state WHERE person_id = 2", String.class));
    }
}
