package com.ieltspath.assessment.application.port;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Links independent examiner reviews to the frozen answers of a test. All reads are local. */
public interface TestExaminerReviewStore {
    Optional<Essay> essay(UUID submissionId);
    void link(UUID reviewId, UUID attemptId, UUID itemId, String skill);
    List<Review> forAttempt(UUID attemptId);
    Optional<Review> find(UUID reviewId);
    boolean hasPendingCourseTest(UUID learnerId, UUID packageVersionId);
    /** A bounded candidate snapshot; workers must recheck and claim each job in its own transaction. */
    List<UUID> legacyJobIds(int limit);
    Optional<LegacyJob> lockLegacyJob(UUID jobId);
    void cancelLegacy(UUID jobId);
    /**
     * What the examiner marked on the finished reviews of an attempt, by review id: the essay with the marked pieces, or the
     * Speaking notes. Read only for the learner's own report.
     */
    default java.util.Map<UUID, Marks> marksForAttempt(UUID attemptId) { return java.util.Map.of(); }

    record Essay(UUID submissionId, UUID attemptId, UUID itemId, UUID learnerId, String attemptType,
                 String text, JsonNode question, JsonNode answer) {}
    record Review(UUID reviewId, UUID attemptId, UUID itemId, UUID submissionId, UUID learnerId,
                  String status, BigDecimal band, JsonNode criteria, List<String> errorCodes, String feedback,
                  UUID examinerId, String skill) {
        public boolean done() { return "DONE".equals(status); }
    }
    /** The storage key of one answer the learner recorded for a review, by its position; empty when there is none. */
    default Optional<String> recordingKey(UUID reviewId, int index) { return Optional.empty(); }
    /** {@code questions} is the question of each recorded answer, in recording order; Speaking only. */
    record Marks(String essayText, JsonNode annotations, JsonNode speakingDetail, List<String> questions) {}
    record LegacyJob(UUID jobId, UUID attemptId, UUID itemId, UUID submissionId, String attemptType, String reason) {}
}
