package com.open.spring.mvc.loginactivity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Creates the login_event table for databases managed with ddl-auto=none. The columns match the
 * schema Hibernate generates for LoginEventEntity; the identity and timestamp types differ between
 * SQLite and MySQL, so they are chosen from the database product name.
 */
@Component
@RequiredArgsConstructor
public class LoginEventTableInitializer {

    static final String TABLE = "login_event";

    private static final Logger logger = LoggerFactory.getLogger(LoginEventTableInitializer.class);

    private final JdbcTemplate jdbcTemplate;

    @Bean
    public ApplicationRunner migrateLoginEvent() {
        return args -> initialize();
    }

    void initialize() {
        try {
            String product = jdbcTemplate.execute(
                    (ConnectionCallback<String>) connection -> connection.getMetaData().getDatabaseProductName());
            String name = product == null ? "" : product.toLowerCase();
            boolean mySql = name.contains("mysql") || name.contains("mariadb");
            String id = mySql ? "id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY" : "id INTEGER PRIMARY KEY AUTOINCREMENT";
            String timestamp = mySql ? "DATETIME(6)" : "TIMESTAMP";
            // Unquoted names so the statements run on SQLite and MySQL.
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                    + id + ", "
                    + "uid VARCHAR(255) NOT NULL, "
                    + "happened_at " + timestamp + " NOT NULL, "
                    + "outcome VARCHAR(10) NOT NULL, "
                    + "user_agent VARCHAR(255), "
                    + "seen BOOLEAN NOT NULL)");
        } catch (DataAccessException e) {
            logger.warn("Could not create the {} table: {}", TABLE, e.getMessage());
        }
        try {
            jdbcTemplate.execute("CREATE INDEX idx_login_event_uid_time ON " + TABLE + " (uid, happened_at)");
        } catch (DataAccessException e) {
            // Already there.
        }
    }
}
