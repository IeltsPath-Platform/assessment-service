package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.port.ExaminerDirectory;
import com.ieltspath.assessment.application.port.HumanGradingCreditPort;
import com.ieltspath.assessment.application.port.MockExaminerCreditIntents;
import com.ieltspath.assessment.application.port.MockExaminerStore;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.ExaminerUnavailableException;
import com.ieltspath.assessment.domain.exception.HumanGradingCreditConflictException;
import com.ieltspath.assessment.domain.exception.HumanGradingCreditInsufficientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.util.UUID;

/** Durable forward recovery and terminal compensation. No network call runs under a transaction or local lock. */
@Service
public class MockExaminerCreditRecovery {
    private static final Logger log = LoggerFactory.getLogger(MockExaminerCreditRecovery.class);
    private final MockExaminerCreditIntents intents;
    private final MockExaminerStore store;
    private final HumanGradingCreditPort credits;
    private final HumanReviewService reviews;
    private final ExaminerDirectory examiners;
    private final TransactionOperations transaction;

    public MockExaminerCreditRecovery(MockExaminerCreditIntents intents, MockExaminerStore store,
                                     HumanGradingCreditPort credits, HumanReviewService reviews,
                                     ExaminerDirectory examiners, TransactionOperations transaction) {
        this.intents = intents;
        this.store = store;
        this.credits = credits;
        this.reviews = reviews;
        this.examiners = examiners;
        this.transaction = transaction;
    }

    public void reconcile(UUID id) {
        var intent = intents.find(id).orElse(null);
        if (intent == null) return;
        if ("PENDING".equals(intent.status())) {
            try {
                var examiner = examiners.find(intent.examinerId()).orElseThrow(
                        () -> new AssessmentNotFoundException("Không tìm thấy giám khảo. Vui lòng chọn giám khảo khác."));
                var work = intents.work(id);
                for (var one : work) {
                    if ("PENDING".equals(one.status())) credits.consumeMock(intent.userId(), one.creditKey());
                }
                transaction.executeWithoutResult(status -> {
                    if (!"PENDING".equals(intents.lock(id).status())) return;
                    for (var one : intents.work(id)) {
                        var review = reviews.createPrepared(one.review(), examiner);
                        store.link(review.reviewSubmissionId(), intent.attemptId(), intent.skill(), one.attemptItemId(), one.creditKey());
                    }
                    intents.opened(id);
                });
            } catch (AssessmentNotFoundException | ExaminerUnavailableException | HumanGradingCreditConflictException
                     | HumanGradingCreditInsufficientException refused) {
                boolean aborted = Boolean.TRUE.equals(transaction.execute(status -> {
                    intents.lock(id);
                    return intents.abort(id);
                }));
                refund(id);
                // A concurrent worker may have opened the same generation before the refusal was settled.
                if (aborted || !"OPENED".equals(intents.find(id).orElseThrow().status())) throw refused;
            }
        }
        refund(id);
    }

    /** Failure leaves REFUND_PENDING intact and visible; another request or the scheduler retries it. */
    public void refund(UUID intentId) {
        var intent = intents.find(intentId).orElse(null);
        if (intent == null) return;
        for (var one : intents.work(intentId)) {
            if (!"REFUND_PENDING".equals(one.status())) continue;
            try {
                credits.closeMock(intent.userId(), one.creditKey());
                transaction.executeWithoutResult(status -> intents.refunded(one.creditKey()));
            } catch (RuntimeException failure) {
                log.warn("Mock examiner refund remains pending: intent={}, errorType={}", intentId,
                        failure.getClass().getSimpleName());
            }
        }
        transaction.executeWithoutResult(status -> intents.finishRefund(intentId));
    }
}
