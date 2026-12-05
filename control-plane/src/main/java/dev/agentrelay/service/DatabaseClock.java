package dev.agentrelay.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;

/** All lease and scheduling decisions use the database's clock, never app/worker time. */
@Component
public class DatabaseClock {
    private final JdbcTemplate jdbcTemplate;

    public DatabaseClock(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Instant now() {
        Timestamp value = jdbcTemplate.queryForObject("SELECT CURRENT_TIMESTAMP(6)", Timestamp.class);
        if (value == null) {
            throw new IllegalStateException("Database returned no current timestamp");
        }
        return value.toInstant();
    }
}
