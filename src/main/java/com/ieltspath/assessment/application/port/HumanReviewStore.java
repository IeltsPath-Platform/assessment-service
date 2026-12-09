package com.ieltspath.assessment.application.port;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface HumanReviewStore {
    Review create(CreateReview review);
    Optional<ReviewResult> find(UUID reviewId, UUID learnerId);

    /** Whether a review was already requested with this id, so a repeated request is not checked again. */
    boolean exists(UUID requestId);

    /** The grading job of a standalone review, to tell the examiner about it. */
    UUID jobIdOf(UUID reviewSubmissionId);
    /**
     * Stores the examiner's review and finishes the job. Returns who must be told when this call finished it, and empty
     * when the same review had already been stored (a repeated request), so the learner is told once. A short writing
     * review is stored with a null {@code band}, {@code criteria} and (optionally) {@code feedback}, and the examiner's
     * {@code checklist} judgments instead; every other review has a null {@code checklist}.
     */
    Optional<Completed> complete(UUID jobId, UUID examinerId, BigDecimal band, JsonNode criteria, List<String> errorCodes,
                                 String feedback, JsonNode annotations, JsonNode speakingDetail, JsonNode checklist,
                                 JsonNode taskPoints);

    default Optional<Completed> complete(UUID jobId, UUID examinerId, BigDecimal band, JsonNode criteria,
                                         List<String> errorCodes, String feedback, JsonNode annotations,
                                         JsonNode speakingDetail, JsonNode checklist) {
        return complete(jobId, examinerId, band, criteria, errorCodes, feedback, annotations, speakingDetail, checklist, null);
    }

    Optional<List<String>> taskPointCodesOf(UUID jobId);

    /**
     * The codes of the checklist items of a short writing review job, in the order they were requested; empty when the job
     * is not a short writing review.
     */
    Optional<List<String>> checklistCodesOf(UUID jobId);

    /** How many recordings a Speaking review job lists; empty when the job is not a Speaking review. */
    Optional<Integer> recordingCountOf(UUID jobId);

    /** {@code sourceSubmissionId} is the learner's essay in Learning, the id the result is applied to. */
    record Completed(UUID learnerId, UUID reviewSubmissionId, UUID sourceSubmissionId, String skill) {}

    /** The essay of a standalone review job, for checking the errors an examiner marked in it. */
    Optional<String> essay(UUID jobId);

    /** WRITING or SPEAKING: what kind of answer a standalone review job grades; empty when the job is not one. */
    Optional<String> skillOf(UUID jobId);

    /**
     * The recording of a Speaking review job that the examiner who holds the job may listen to, in the order the answers
     * were listed. Empty when the job is not a Speaking review, is not held by this examiner, or has no such recording.
     */
    Optional<Recording> recordingFor(UUID jobId, UUID examinerId, int index);

    record Recording(UUID learnerId, String objectKey) {}

    /** Keeps the examiner's unfinished review. Only the examiner who claimed the job, and only until it is completed. */
    void saveDraft(UUID jobId, UUID examinerId, JsonNode payload);

    /** The unfinished review of the examiner who claimed the job; empty when none was saved. */
    Optional<Draft> draft(UUID jobId, UUID examinerId);

    /**
     * {@code skill} is WRITING (essay and task are set) or SPEAKING (recordings are set, as a JSON array of
     * {@code {partNo, questionNo, question, objectKey, durationMs}}).
     */
    record CreateReview(UUID requestId, UUID learnerId, UUID sourceSubmissionId, String source, String skill, String task,
                        JsonNode promptSnapshot, String essay, JsonNode rubric, JsonNode recordings, UUID examinerId,
                        String systemReason) {
        /** A request read back from stored JSON carries a JSON null where there are no recordings; it means none. */
        public CreateReview {
            if (recordings != null && recordings.isNull()) recordings = null;
        }

        public CreateReview(UUID requestId, UUID learnerId, UUID sourceSubmissionId, String source, String skill, String task,
                            JsonNode promptSnapshot, String essay, JsonNode rubric, JsonNode recordings, UUID examinerId) {
            this(requestId, learnerId, sourceSubmissionId, source, skill, task, promptSnapshot, essay, rubric, recordings,
                    examinerId, null);
        }

        /** A Writing review. */
        public CreateReview(UUID requestId, UUID learnerId, UUID sourceSubmissionId, String source, String task,
                            JsonNode promptSnapshot, String essay, JsonNode rubric, UUID examinerId) {
            this(requestId, learnerId, sourceSubmissionId, source, "WRITING", task, promptSnapshot, essay, rubric, null,
                    examinerId);
        }
    }
    record Review(UUID requestId, UUID reviewSubmissionId, String status) {}
    /**
     * {@code speakingDetail} is what a Speaking examiner added to the bands (notes, per-question comments, summary); null
     * otherwise. {@code checklist} is the examiner's {@code [{code, judgment}]} of a short writing review, which has no
     * band and no criteria; null otherwise.
     */
    record ReviewResult(UUID reviewSubmissionId, String status, BigDecimal band, JsonNode criteria,
                        List<String> errorCodes, String feedback, JsonNode annotations, UUID examinerId,
                        JsonNode speakingDetail, JsonNode checklist, boolean systemSent, JsonNode taskPoints) {
        public ReviewResult(UUID reviewSubmissionId, String status, BigDecimal band, JsonNode criteria,
                            List<String> errorCodes, String feedback, JsonNode annotations, UUID examinerId,
                            JsonNode speakingDetail, JsonNode checklist, boolean systemSent) {
            this(reviewSubmissionId, status, band, criteria, errorCodes, feedback, annotations, examinerId,
                    speakingDetail, checklist, systemSent, null);
        }
        public ReviewResult(UUID reviewSubmissionId, String status, BigDecimal band, JsonNode criteria,
                            List<String> errorCodes, String feedback, JsonNode annotations, UUID examinerId,
                            JsonNode speakingDetail, JsonNode checklist) {
            this(reviewSubmissionId, status, band, criteria, errorCodes, feedback, annotations, examinerId,
                    speakingDetail, checklist, false);
        }
        public ReviewResult(UUID reviewSubmissionId, String status, BigDecimal band, JsonNode criteria,
                            List<String> errorCodes, String feedback, JsonNode annotations, UUID examinerId,
                            JsonNode speakingDetail) {
            this(reviewSubmissionId, status, band, criteria, errorCodes, feedback, annotations, examinerId,
                    speakingDetail, null);
        }

        public ReviewResult(UUID reviewSubmissionId, String status, BigDecimal band, JsonNode criteria,
                            List<String> errorCodes, String feedback, JsonNode annotations, UUID examinerId) {
            this(reviewSubmissionId, status, band, criteria, errorCodes, feedback, annotations, examinerId, null);
        }
    }
    record Draft(JsonNode payload, Instant savedAt) {}
}
