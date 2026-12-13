package com.ieltspath.assessment.infrastructure.scheduler;

import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.service.AttemptGradingRouter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

/**
 * Marks Speaking requests of placement tests and mock exams past their deadline as failed and lets grading finalize.
 * Each overdue attempt has its own transaction: one that cannot be finalized rolls back alone and is tried again on the
 * next run, and the others are not held back. Two instances never take the same attempt (the claim skips locked rows).
 */
@Component
public class PlacementSpeakingTimeoutScheduler {
    private static final Logger log = LoggerFactory.getLogger(PlacementSpeakingTimeoutScheduler.class);
    static final int BATCH = 50;

    private final PlacementSpeakingGradeStore grades;
    private final AttemptGradingRouter grading;
    private final TransactionTemplate perAttempt;

    public PlacementSpeakingTimeoutScheduler(PlacementSpeakingGradeStore grades, AttemptGradingRouter grading,
                                             PlatformTransactionManager transactions) {
        this.grades = grades;
        this.grading = grading;
        this.perAttempt = new TransactionTemplate(transactions);
    }

    @Scheduled(fixedDelayString = "${assessment.placement.speaking-grading.timeout-poll-ms:30000}")
    public void expire() {
        Instant now = Instant.now();
        for (var attemptId : grades.expiredPending(now, BATCH)) {
            try {
                perAttempt.executeWithoutResult(status -> {
                    if (grades.failExpired(attemptId, now)) grading.completeIfGraded(attemptId);
                });
            } catch (RuntimeException failure) {
                // The attempt stays pending, so the next run tries it again; the others in this batch are unaffected.
                log.warn("Speaking timeout for attempt {} could not be applied: {}", attemptId, failure.toString());
            }
        }
    }
}
