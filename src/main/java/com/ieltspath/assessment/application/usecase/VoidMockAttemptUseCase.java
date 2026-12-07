package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/** Gives a mock exam's slot back after Learning could not grade it; repeating the call changes nothing. */
@Service
public class VoidMockAttemptUseCase {
    private final AssessmentAttemptRepository attempts;

    public VoidMockAttemptUseCase(AssessmentAttemptRepository attempts) {
        this.attempts = attempts;
    }

    @Transactional
    public void execute(UUID userId, UUID attemptId) {
        var attempt = attempts.findByIdAndUserId(attemptId, userId)
                .orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy bài thi thử."));
        attempt.voidMock(Instant.now());
        attempts.save(attempt);
    }
}