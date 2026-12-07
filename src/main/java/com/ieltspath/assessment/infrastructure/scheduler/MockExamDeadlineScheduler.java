package com.ieltspath.assessment.infrastructure.scheduler;

import com.ieltspath.assessment.application.usecase.MockExamSweeper;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Locks the skills of mock exams whose time has run out and submits the exams that have ended, so a learner who closes
 * the tab is graded on what they handed in without coming back.
 */
@Component
public class MockExamDeadlineScheduler {
    private static final Logger log = LoggerFactory.getLogger(MockExamDeadlineScheduler.class);
    private static final int BATCH = 200;

    private final AssessmentAttemptRepository attempts;
    private final MockExamSweeper sweeper;

    public MockExamDeadlineScheduler(AssessmentAttemptRepository attempts, MockExamSweeper sweeper) {
        this.attempts = attempts;
        this.sweeper = sweeper;
    }

    @Scheduled(fixedDelayString = "${assessment.mock.sweep-ms:15000}", initialDelayString = "${assessment.mock.sweep-ms:15000}")
    public void sweep() {
        for (UUID attemptId : attempts.findRunningMockAttemptIds(BATCH)) {
            try {
                sweeper.sweep(attemptId);
            } catch (RuntimeException failure) {
                // One broken attempt must not stop the others; it is tried again on the next run.
                log.warn("Mock exam {} could not be advanced: {}", attemptId, failure.toString());
            }
        }
    }
}
