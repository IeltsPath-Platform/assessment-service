package com.ieltspath.assessment.application.port;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The examiner reviews a learner asked for on a mock exam. */
public interface MockExaminerStore {
    /** The learner's essays of the attempt that the AI graded: what an examiner can be asked to grade again. */
    List<Essay> gradedEssays(UUID attemptId, UUID userId);

    /** Ties a review to its attempt; a repeat of the same review changes nothing. */
    void link(UUID reviewSubmissionId, UUID attemptId, String skill, UUID attemptItemId, UUID creditKey);

    List<Review> reviews(UUID attemptId);

    Optional<Target> targetOf(UUID reviewSubmissionId);

    /** What the examiner marked on the finished reviews of a mock exam, by review id, for the learner's own report. */
    default Map<UUID, com.ieltspath.assessment.application.result.PlacementResult.ExaminerMarks> marksForAttempt(UUID attemptId) {
        return Map.of();
    }

    /** The storage key of one answer the learner recorded for a review, by its position; empty when there is none. */
    default Optional<String> recordingKey(UUID reviewSubmissionId, int index) { return Optional.empty(); }

    /** The mock exam skills the given grading jobs belong to, each once; jobs of other work are ignored. */
    List<Target> targetsOfJobs(List<UUID> jobIds);

    record Essay(UUID attemptItemId, UUID submissionId, String task, String prompt, String text, BigDecimal aiBand,
                 String imagesJson) {}

    /** {@code jobStatus} is the grading job's: COMPLETED and CANCELLED are final, anything else is still open. */
    record Review(UUID reviewSubmissionId, UUID jobId, UUID attemptItemId, String skill, String task, UUID creditKey,
                  String jobStatus, UUID examinerId, BigDecimal band, String feedback, Instant requestedAt,
                  int examinerChanges, String criteria) {
        public Review(UUID reviewSubmissionId, UUID jobId, UUID attemptItemId, String skill, String task, UUID creditKey,
                      String jobStatus, UUID examinerId, BigDecimal band, String feedback, Instant requestedAt,
                      int examinerChanges) {
            this(reviewSubmissionId,jobId,attemptItemId,skill,task,creditKey,jobStatus,examinerId,band,feedback,
                    requestedAt,examinerChanges,null);
        }
        public boolean open() {
            return !"COMPLETED".equals(jobStatus) && !"CANCELLED".equals(jobStatus);
        }
    }

    record Target(UUID attemptId, String skill) {}
}
