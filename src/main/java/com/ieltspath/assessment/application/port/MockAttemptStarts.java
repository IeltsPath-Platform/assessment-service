package com.ieltspath.assessment.application.port;

import java.util.Optional;
import java.util.UUID;

/** Remembers which attempt a mock start request opened, so a repeat of the request opens nothing new. */
public interface MockAttemptStarts {
    /** The attempt this request opened for this learner, if any. */
    Optional<UUID> findAttemptId(UUID requestId, UUID userId);

    /** Whether the id was used by another learner; such a request must be refused, not replayed. */
    boolean usedByAnotherLearner(UUID requestId, UUID userId);

    void record(UUID requestId, UUID userId, UUID attemptId);
}