package com.open.spring.mvc.assignments;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/** Initializes the similarity_flag table for databases managed with ddl-auto=none. */
@Component
@RequiredArgsConstructor
public class SimilarityFlagTableInitializer {

    static final String TABLE = "similarity_flag";

    private final JdbcTemplate jdbcTemplate;

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 1)
    public ApplicationRunner migrateSimilarityFlag() {
        return args -> initialize();
    }

    void initialize() {
        TableSchema schema = TableSchema.of(jdbcTemplate);
        schema.createTable(TABLE,
                schema.idColumn(),
                "scan_id BIGINT NOT NULL",
                "submission_a_id BIGINT NOT NULL",
                "submission_b_id BIGINT NOT NULL",
                "submitter_a_name VARCHAR(255)",
                "submitter_b_name VARCHAR(255)",
                "revision_a INTEGER",
                "revision_b INTEGER",
                "score INTEGER NOT NULL",
                "prefilter_similarity " + schema.decimal(),
                "reason TEXT",
                "text_a TEXT",
                "text_b TEXT");
        schema.createIndex("idx_similarity_flag_scan", TABLE, "scan_id");
    }
}
