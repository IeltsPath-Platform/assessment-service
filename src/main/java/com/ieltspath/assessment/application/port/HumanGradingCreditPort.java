package com.ieltspath.assessment.application.port;

import java.util.UUID;

/** The human-grading credits of Access, spent with the bearer token of the learner who asks. */
public interface HumanGradingCreditPort {
    /** Spends the submission credit; true when this call spent it, false when it had been spent before. */
    boolean consume(UUID submissionId);

    /** Gives the credit of the submission back; idempotent. */
    void refund(UUID submissionId);

    /** A persisted mock intent may be replayed by a worker without a learner session. */
    boolean consumeMock(UUID userId, UUID creditKey);

    /** Refunds and permanently fences a mock key, even when its debit has not arrived yet. */
    void closeMock(UUID userId, UUID creditKey);
}
