package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.ieltspath.assessment.application.port.PlacementAttemptLock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/** A transaction-scoped PostgreSQL advisory lock per learner. */
@Repository
public class JdbcPlacementAttemptLock implements PlacementAttemptLock {
    private final JdbcTemplate jdbc;

    public JdbcPlacementAttemptLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void lockStartsOf(UUID userId) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {},
                "assessment-placement:" + userId);
    }

    @Override
    public void lockMockStartsOf(UUID userId) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {},
                "assessment-mock:" + userId);
    }
}
