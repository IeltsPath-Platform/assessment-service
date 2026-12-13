package com.ieltspath.assessment.domain.repository;

import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;

public interface AssessmentAttemptRepository {
    AssessmentAttempt save(AssessmentAttempt attempt);
    Optional<AssessmentAttempt> findById(UUID id);
    Optional<AssessmentAttempt> findByIdAndUserId(UUID id, UUID userId);
    /**
     * Waits for any other writer of this attempt and holds it until the transaction ends. Read the attempt after this,
     * so a save cannot slip in between the status check and the grading of a submit.
     */
    void lockForChange(UUID id);
    List<AssessmentAttempt> findByUserId(UUID userId);
    /** The learner's attempts of one package version and type, newest first, in any status. */
    List<AssessmentAttempt> findNewestFirst(UUID userId, UUID packageVersionId,
                                            com.ieltspath.assessment.domain.vo.AttemptType type);
    long countPlacementAttemptsSince(UUID userId, Instant since);
    /**
     * Mock attempts started since then, not counting cancelled ones or ones whose result is partial: an attempt whose fee
     * is given back also gives its slot back.
     */
    long countMockAttemptsSince(UUID userId, Instant since);

    /** Start of the oldest mock attempt counted since then, empty when none is. */
    java.util.Optional<Instant> earliestMockAttemptSince(UUID userId, Instant since);
    /** The learner's mock attempt that is still in progress, if any; a learner has at most one. */
    Optional<AssessmentAttempt> findRunningMockAttempt(UUID userId);
    /** Mock attempts still running, oldest first, for the job that closes the ones whose time has run out. */
    List<UUID> findRunningMockAttemptIds(int limit);
    /** The attempt, locked for this transaction, unless another instance holds it or it is no longer running. */
    Optional<AssessmentAttempt> lockRunningById(UUID id);
}
