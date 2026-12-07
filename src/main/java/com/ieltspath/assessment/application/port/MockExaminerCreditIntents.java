package com.ieltspath.assessment.application.port;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Durable orchestration of mock review credits. Local transitions and review creation share one transaction. */
public interface MockExaminerCreditIntents {
    record Intent(UUID id, UUID userId, UUID attemptId, String skill, UUID examinerId, String status) {}
    record Work(UUID creditKey, UUID attemptItemId, HumanReviewStore.CreateReview review, String status) {}

    Intent prepare(Intent proposed, List<Work> work);
    Optional<Intent> current(UUID attemptId, String skill);
    Optional<Intent> find(UUID id);
    Intent lock(UUID id);
    List<Work> work(UUID intentId);
    void opened(UUID id);
    boolean abort(UUID id);
    void refundPending(UUID creditKey);
    void refunded(UUID creditKey);
    void finishRefund(UUID intentId);
    List<UUID> recoverable(int limit);
    boolean refundPendingFor(UUID attemptId, String skill);
}
