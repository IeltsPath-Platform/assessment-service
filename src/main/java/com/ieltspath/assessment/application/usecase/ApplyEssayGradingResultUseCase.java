package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.EssayGradingStore;
import com.ieltspath.assessment.application.service.EssayGradingHandOver;
import com.ieltspath.events.assessment.EssayGradingCompletedV1;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Applies what the grader sent back for one or more essays of an attempt: graded essays are completed, the others are moved on at once
 * (an examiner, or no Writing score for a placement test), and the attempt is completed when nothing is left waiting.
 * It all happens in one transaction, so a result never half applies.
 */
@Service
public class ApplyEssayGradingResultUseCase {
    private final EssayGradingStore grades;
    private final EssayGradingHandOver handOver;

    public ApplyEssayGradingResultUseCase(EssayGradingStore grades, EssayGradingHandOver handOver) {
        this.grades = grades;
        this.handOver = handOver;
    }

    @Transactional
    public void apply(UUID eventId, EssayGradingCompletedV1.Data data) {
        grades.record(eventId, data, Instant.now()).forEach(handOver::handOver);
        handOver.completeAttemptIfGraded(data.attemptId());
    }
}
