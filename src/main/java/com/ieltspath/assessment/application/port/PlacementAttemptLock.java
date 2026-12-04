package com.ieltspath.assessment.application.port;

import java.util.UUID;

/** Serialises the starts of placement attempts of one learner, so the limit per day cannot be passed by two at once. */
public interface PlacementAttemptLock {
    /** Waits for the learner's lock, which is held until the running transaction ends. Call inside a transaction. */
    void lockStartsOf(UUID userId);
}
