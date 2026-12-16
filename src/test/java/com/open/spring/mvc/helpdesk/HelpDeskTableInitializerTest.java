package com.open.spring.mvc.helpdesk;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Runs the initializer against a real in-memory SQLite database. */
class HelpDeskTableInitializerTest {

    private SingleConnectionDataSource dataSource;
    private JdbcTemplate jdbc;
    private HelpDeskTableInitializer initializer;

    @BeforeEach
    void setUp() {
        dataSource = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        jdbc = new JdbcTemplate(dataSource);
        initializer = new HelpDeskTableInitializer(jdbc);
    }

    @AfterEach
    void tearDown() {
        dataSource.destroy();
    }

    private List<String> columns(String table) {
        return jdbc.queryForList("SELECT name FROM pragma_table_info('" + table + "')", String.class);
    }

    @Test
    void createsBothTablesWithEveryEntityColumn() {
        initializer.initialize();

        assertEquals(List.of("id", "version", "requester_uid", "requester_name", "lesson_url", "lesson_title", "course",
                "part", "description", "urgency", "status", "helper_uid", "helper_name", "conversation_id", "created_at",
                "updated_at", "matched_at", "resolved_at"), columns(HelpDeskTableInitializer.REQUESTS));
        assertEquals(List.of("uid", "version", "name", "bio", "expertise", "courses", "available", "helped_count",
                "updated_at"), columns(HelpDeskTableInitializer.HELPERS));
    }

    @Test
    void runningAgainKeepsExistingRows() {
        initializer.initialize();
        jdbc.update("INSERT INTO help_desk_helper (uid, name, updated_at) VALUES ('ben', 'Ben', 1)");

        initializer.initialize();

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM help_desk_helper", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT helped_count FROM help_desk_helper", Integer.class));
    }
}
