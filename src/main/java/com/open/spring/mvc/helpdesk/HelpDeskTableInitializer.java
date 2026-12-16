package com.open.spring.mvc.helpdesk;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Creates the Help Desk's two tables for databases managed with ddl-auto=none.
 *
 * It only creates a table that is missing; an existing table and its rows are never changed. The columns match
 * the names Hibernate maps HelpRequestEntity's and HelperProfileEntity's fields to. Unquoted lowercase names and
 * plain types, with ids and times set in Java, so the same statements run on SQLite and MySQL.
 */
@Component
@RequiredArgsConstructor
public class HelpDeskTableInitializer {

    static final String REQUESTS = "help_desk_request";
    static final String HELPERS = "help_desk_helper";

    private static final Logger logger = LoggerFactory.getLogger(HelpDeskTableInitializer.class);

    private final JdbcTemplate jdbcTemplate;

    @Bean
    public ApplicationRunner createHelpDeskTables() {
        return args -> initialize();
    }

    void initialize() {
        create(REQUESTS, "CREATE TABLE IF NOT EXISTS " + REQUESTS + " ("
                + "id varchar(36) NOT NULL PRIMARY KEY, "
                + "version bigint NOT NULL DEFAULT 0, "
                + "requester_uid varchar(255) NOT NULL, "
                + "requester_name varchar(255) NOT NULL, "
                + "lesson_url varchar(512) NOT NULL, "
                + "lesson_title varchar(255) NOT NULL, "
                + "course varchar(255), "
                + "part varchar(255) NOT NULL, "
                + "description text NOT NULL, "
                + "urgency varchar(255) NOT NULL, "
                + "status varchar(255) NOT NULL, "
                + "helper_uid varchar(255), "
                + "helper_name varchar(255), "
                + "conversation_id bigint, "
                + "created_at bigint NOT NULL, "
                + "updated_at bigint NOT NULL, "
                + "matched_at bigint, "
                + "resolved_at bigint)");
        create(HELPERS, "CREATE TABLE IF NOT EXISTS " + HELPERS + " ("
                + "uid varchar(255) NOT NULL PRIMARY KEY, "
                + "version bigint NOT NULL DEFAULT 0, "
                + "name varchar(255) NOT NULL, "
                + "bio text, "
                + "expertise text, "
                + "courses varchar(255), "
                + "available boolean NOT NULL DEFAULT FALSE, "
                + "helped_count integer NOT NULL DEFAULT 0, "
                + "updated_at bigint NOT NULL)");
    }

    private void create(String table, String statement) {
        try {
            jdbcTemplate.execute(statement);
        } catch (DataAccessException e) {
            // The rest of Spring keeps running; /api/help-desk answers 500 until the table exists.
            logger.warn("Could not create the {} table: {}", table, e.getMessage());
        }
    }
}
