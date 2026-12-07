package com.ieltspath.assessment.infrastructure.scheduler;

import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.service.AttemptGradingRouter;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/** Marks Speaking requests of placement tests and mock exams past their deadline as failed and lets grading finalize. */
@Component
public class PlacementSpeakingTimeoutScheduler {
    private final PlacementSpeakingGradeStore grades;
    private final AttemptGradingRouter grading;

    public PlacementSpeakingTimeoutScheduler(PlacementSpeakingGradeStore grades, AttemptGradingRouter grading) {
        this.grades = grades; this.grading = grading;
    }

    @Scheduled(fixedDelayString = "${assessment.placement.speaking-grading.timeout-poll-ms:30000}")
    @Transactional
    public void expire() {
        for (var attemptId : grades.failExpired(Instant.now(), 50)) grading.completeIfGraded(attemptId);
    }
}
