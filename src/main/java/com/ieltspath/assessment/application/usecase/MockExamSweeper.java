package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/** Advances one mock exam in its own transaction, skipping it when another instance already holds it. */
@Service
public class MockExamSweeper {
    private final AssessmentAttemptRepository attempts;
    private final MockExamProgress progress;

    public MockExamSweeper(AssessmentAttemptRepository attempts, MockExamProgress progress) {
        this.attempts = attempts;
        this.progress = progress;
    }

    @Transactional
    public void sweep(UUID attemptId) {
        attempts.lockRunningById(attemptId).ifPresent(attempt -> progress.advance(attempt, Instant.now()));
    }
}
