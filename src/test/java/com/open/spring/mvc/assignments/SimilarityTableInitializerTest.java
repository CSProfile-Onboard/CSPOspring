package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Runs both similarity initializers against a real in-memory SQLite database, twice. */
class SimilarityTableInitializerTest {

    private SingleConnectionDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        dataSource = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterEach
    void tearDown() {
        dataSource.destroy();
    }

    private List<String> columns(String table) {
        return jdbc.queryForList("SELECT name FROM pragma_table_info('" + table + "')", String.class);
    }

    @Test
    void createsTheScanTable() {
        new SimilarityScanTableInitializer(jdbc).initialize();
        new SimilarityScanTableInitializer(jdbc).initialize();
        assertEquals(List.of("id", "assignment_id", "started_by_id", "status", "started_at", "finished_at",
                "submissions_compared", "submissions_unreadable", "pairs_sent_to_ai", "pairs_skipped", "error_code"),
                columns("similarity_scan"));
    }

    @Test
    void createsTheFlagTable() {
        new SimilarityFlagTableInitializer(jdbc).initialize();
        new SimilarityFlagTableInitializer(jdbc).initialize();
        assertEquals(List.of("id", "scan_id", "submission_a_id", "submission_b_id", "submitter_a_name",
                "submitter_b_name", "revision_a", "revision_b", "score", "prefilter_similarity", "reason",
                "text_a", "text_b"), columns("similarity_flag"));
    }
}
