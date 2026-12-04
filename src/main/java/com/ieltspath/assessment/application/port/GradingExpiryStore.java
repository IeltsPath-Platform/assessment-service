package com.ieltspath.assessment.application.port;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The open Mentor reviews (a Writing or Speaking answer the learner sent to the examiner they chose) whose learner was told
 * the examiner is late and did nothing since: neither changed the examiner, cancelled, nor chose to keep waiting. Exam
 * attempts are never included: they hold up a result and have no credit of their own to give back.
 */
public interface GradingExpiryStore {
    /**
     * Locks up to {@code limit} open reviews whose learner was told they are late at or before {@code noticedBefore} and has not
     * chosen to keep waiting. Rows another instance holds are skipped.
     */
    List<ExpiringJob> claimToCancel(Instant noticedBefore, int limit);

    /** Closes the reviews and drops the unfinished work of their examiners, so nobody can grade them any more. */
    void cancel(Collection<UUID> jobIds, Instant at);

    /** {@code submissionId} is the learner's essay or Speaking answer: the key Access spent the credit under. */
    record ExpiringJob(UUID id, UUID learnerId, UUID examinerId, UUID submissionId, String skill) {}
}
