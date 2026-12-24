package com.ieltspath.assessment.application.port;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * AI jobs and retained legacy attached examiner jobs for test essays. AI jobs use {@code gate-essay:{attemptItemId}:ai};
 * legacy human jobs use {@code gate-essay:{attemptItemId}:human}. New fallback reviews use {@link TestExaminerReviewStore}.
 */
public interface GateEssayJobStore {
    /** The newest SUBMITTED text submission of each attempt item that has one; blank (whitespace-only) text is left out. */
    Map<UUID, UUID> submittedEssays(Collection<UUID> attemptItemIds);

    /** Attempt items the learner handed an essay in for, blank or not. */
    java.util.Set<UUID> itemsWithEssayHandIn(Collection<UUID> attemptItemIds);

    /** Queues free AI jobs for the submitted items unless their idempotency keys already exist. */
    void enqueueAi(Map<UUID, UUID> submissionByAttemptItem, UUID userId);

    /** Queues a job for a human examiner unless one with {@code idempotencyKey} exists. */
    void enqueueHuman(UUID submissionId, UUID userId, String idempotencyKey);

    void enqueueHuman(UUID submissionId, UUID userId, String idempotencyKey, String reason);

    /** True when a job with {@code idempotencyKey} exists, whatever its status. */
    boolean jobExists(String idempotencyKey);

    /** Includes explicit blank submissions for omitted course essays so every essay is discoverable. */
    void enqueueCourseHuman(Collection<UUID> essayItemIds, UUID userId, Map<UUID, UUID> submitted);

    /** {@code feedback} is the grader's JSON comments, or null when it gave a band only. */
    void complete(UUID jobId, BigDecimal band, String feedback, Instant now);

    default void complete(UUID jobId, BigDecimal band, String feedback, String promptVersion, Instant now) {
        complete(jobId, band, feedback, now);
    }

    void recordComparison(UUID jobId);

    void fail(UUID jobId, Instant now);

    /** The items, of those given, whose essay was sent to AI grading, whether or not it got a grade. */
    java.util.Set<UUID> itemsSentToAi(Collection<UUID> attemptItemIds);

    /** The AI jobs of the attempt's essays. */
    List<JobState> aiJobs(UUID attemptId);

    /** {@code status} is a grading job status; {@code band} and possibly {@code feedback} are set once COMPLETED. */
    record JobState(UUID attemptItemId, String status, BigDecimal band, String feedback, boolean hasContent, UUID submissionId) {
        public JobState(UUID attemptItemId, String status, BigDecimal band, String feedback, boolean hasContent) {
            this(attemptItemId, status, band, feedback, hasContent, null);
        }
        public JobState(UUID attemptItemId, String status, BigDecimal band, String feedback) {
            this(attemptItemId, status, band, feedback, true);
        }

        public JobState(UUID attemptItemId, String status, BigDecimal band) {
            this(attemptItemId, status, band, null, true);
        }
    }
}
