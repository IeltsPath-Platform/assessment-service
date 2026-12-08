package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.ieltspath.assessment.application.port.MockAttemptStarts;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

@Component
public class JdbcMockAttemptStarts implements MockAttemptStarts {
    private final JdbcTemplate jdbc;

    public JdbcMockAttemptStarts(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<UUID> findAttemptId(UUID requestId, UUID userId) {
        return jdbc.queryForList("SELECT attempt_id FROM mock_attempt_starts WHERE request_id = ? AND user_id = ?",
                UUID.class, requestId, userId).stream().findFirst();
    }

    @Override
    public boolean usedByAnotherLearner(UUID requestId, UUID userId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM mock_attempt_starts WHERE request_id = ? AND user_id <> ?", Integer.class,
                requestId, userId);
        return count != null && count > 0;
    }

    @Override
    public void record(UUID requestId, UUID userId, UUID attemptId) {
        jdbc.update("INSERT INTO mock_attempt_starts (request_id, user_id, attempt_id) VALUES (?, ?, ?)",
                requestId, userId, attemptId);
    }
}