package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.GateEssayJobStore;
import com.ieltspath.assessment.application.port.TestExaminerReviewStore;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AssessmentResultRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.vo.GradingJobStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.HashSet;
import java.util.Set;
import com.ieltspath.assessment.domain.vo.AttemptType;

/**
 * Publishes graded items while topic and milestone essays await an examiner, then one complete version when all
 * reviews finish. Course tests wait for every examiner; their asynchronous preview never controls completion.
 */
@Component
public class GateResultAssembler {
    private final AssessmentAttemptRepository attempts;
    private final AssessmentResultRepository results;
    private final AttemptItemRepository attemptItems;
    private final GateEssayJobStore jobs;
    private final AutoGradeAttemptService autoGrader;
    private final ObjectMapper json;
    private final TestExaminerReviewStore reviews;

    public GateResultAssembler(AssessmentAttemptRepository attempts, AssessmentResultRepository results,
                               AttemptItemRepository attemptItems, GateEssayJobStore jobs,
                               AutoGradeAttemptService autoGrader, ObjectMapper json, TestExaminerReviewStore reviews) {
        this.attempts = attempts;
        this.results = results;
        this.attemptItems = attemptItems;
        this.jobs = jobs;
        this.autoGrader = autoGrader;
        this.json = json;
        this.reviews = reviews;
    }

    /** @return true when this call completed the result. */
    @Transactional
    public boolean completeIfGraded(UUID attemptId) {
        // Several essays can finish together; only one of them may create the first result.
        results.lockForAttempt(attemptId);
        var attempt = attempts.findById(attemptId).orElse(null);
        if (attempt == null || !Set.of(AttemptType.TOPIC_GATE, AttemptType.OFFICIAL_PRACTICE, AttemptType.COURSE_GATE)
                .contains(attempt.getAttemptType())) return false;
        var latest = results.findLatestForUpdateByAttemptId(attemptId);
        if (latest.isPresent() && latest.get().isCompleted() && !latest.get().partial()) return false;
        var linkedReviews = reviews.forAttempt(attemptId);
        // Recovered jobs may have an unfinished legacy draft. Preserve it and write a new version.
        // Unconverted manual attempts remain owned by the legacy grading API.
        if (latest.isPresent() && !latest.get().isCompleted() && linkedReviews.isEmpty()) return false;
        List<GateEssayJobStore.JobState> states = jobs.aiJobs(attemptId);
        Map<UUID, GateEssayJobStore.JobState> byItem = new HashMap<>();
        states.forEach(state -> byItem.put(state.attemptItemId(), state));
        Map<UUID, Boolean> essayPassed = new HashMap<>();
        Map<UUID, TestExaminerReviewStore.Review> byReview = new HashMap<>();
        linkedReviews.forEach(review -> byReview.put(review.itemId(), review));
        Set<UUID> pending = new HashSet<>();
        for (AttemptItem item : attemptItems.findByAttemptId(attemptId)) {
            var answer = AnswerSnapshot.parse(json, item.answerSnapshot()).filter(AnswerSnapshot::gradableEssay);
            if (answer.isEmpty()) continue;
            var review = byReview.get(item.id());
            if (review != null) {
                if (!review.done()) pending.add(item.id());
                else essayPassed.put(item.id(), review.band() != null && review.band().compareTo(answer.get().passBand()) >= 0);
                continue;
            }
            var state = byItem.get(item.id());
            if (state == null || !state.hasContent()) {
                essayPassed.put(item.id(), false);
                continue;
            }
            // A course preview cannot replace a missing examiner review.
            if (attempt.getAttemptType() == AttemptType.COURSE_GATE) return false;
            if (!GradingJobStatus.COMPLETED.name().equals(state.status())) return false;
            essayPassed.put(item.id(), state.band() != null && state.band().compareTo(answer.get().passBand()) >= 0);
        }
        var completed = results.findLatestCompletedByAttemptId(attemptId);
        if (!pending.isEmpty() && (attempt.getAttemptType() == AttemptType.COURSE_GATE || completed.isPresent())) return false;
        return autoGrader.grade(attempt, essayPassed, pending, completed.map(result -> result.completedAt()).orElse(null));
    }
}
