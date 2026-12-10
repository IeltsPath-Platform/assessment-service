package com.ieltspath.assessment.application.port;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The open Mentor reviews (a Writing or Speaking answer the learner sent to the examiner they chose) whose learner was told
 * the examiner is late and did nothing since: neither changed the examiner, cancelled, nor chose to keep waiting. Exam
 * attempts are never included: they hold up a result and have no credit of their own to give back. The separate pool
 * claim covers only lesson/practice system reviews whose configurable send deadline elapsed.
 */
public interface GradingExpiryStore {
    /**
     * Locks up to {@code limit} open reviews whose learner was told they are late at or before {@code noticedBefore} and has not
     * chosen to keep waiting. Rows another instance holds are skipped.
     */
    List<ExpiringJob> claimToCancel(Instant noticedBefore, int limit);

    /** Locks overdue lesson/practice pool reviews, skipping rows held by another instance. */
    List<ExpiringJob> claimPoolToCancel(Instant sentBefore, int limit);

    /** Closes the reviews and drops the unfinished work of their examiners, so nobody can grade them any more. */
    void cancel(Collection<UUID> jobIds, Instant at);

    /** {@code submissionId} is the learner's original answer; {@code examinerId} is null for pool expiry. */
    record ExpiringJob(UUID id, UUID learnerId, UUID examinerId, UUID submissionId, String skill) {}
}
