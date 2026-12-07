package com.ieltspath.assessment.application.port;

import java.util.UUID;

/** Serialises the starts of placement and mock attempts of one learner, so the limit per day cannot be passed by two at once. */
public interface PlacementAttemptLock {
    /** Waits for the learner's lock, which is held until the running transaction ends. Call inside a transaction. */
    void lockStartsOf(UUID userId);

    /** The same for mock attempts, which count against a limit of their own. */
    void lockMockStartsOf(UUID userId);
}
