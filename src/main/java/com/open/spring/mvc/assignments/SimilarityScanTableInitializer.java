package com.open.spring.mvc.assignments;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/** Initializes the similarity_scan table for databases managed with ddl-auto=none. */
@Component
@RequiredArgsConstructor
public class SimilarityScanTableInitializer {

    static final String TABLE = "similarity_scan";

    private final JdbcTemplate jdbcTemplate;

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 1)
    public ApplicationRunner migrateSimilarityScan() {
        return args -> initialize();
    }

    void initialize() {
        TableSchema schema = TableSchema.of(jdbcTemplate);
        schema.createTable(TABLE,
                schema.idColumn(),
                "assignment_id BIGINT NOT NULL",
                "started_by_id BIGINT NOT NULL",
                "status VARCHAR(10) NOT NULL",
                "started_at " + schema.timestamp() + " NOT NULL",
                "finished_at " + schema.timestamp(),
                "submissions_compared INTEGER",
                "submissions_unreadable INTEGER",
                "pairs_sent_to_ai INTEGER",
                "pairs_skipped INTEGER",
                "error_code VARCHAR(40)");
        schema.createIndex("idx_similarity_scan_assignment", TABLE, "assignment_id, status");
    }
}
