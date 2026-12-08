package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.port.EssayGradingStore.Ungraded;
import com.ieltspath.assessment.application.port.GateEssayJobStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.UUID;

/**
 * What happens to an essay Learning did not grade (it failed, the learner was past the daily allowance, or Learning never
 * answered): a placement test or a mock exam completes the essay without a band, so the result carries no Writing score;
 * a topic, course or official practice test hands the essay to an examiner. The reason on the examiner's job keeps the
 * old labels.
 */
@Component
public class EssayGradingHandOver {
    private static final Logger log = LoggerFactory.getLogger(EssayGradingHandOver.class);

    private final GateEssayJobStore jobs;
    private final AttemptGradingRouter router;
    private final SystemExaminerReviews systemReviews;
    private final TransactionTemplate afterCommit;
    private final Clock clock = Clock.systemUTC();

    public EssayGradingHandOver(GateEssayJobStore jobs, AttemptGradingRouter router,
                                PlatformTransactionManager transactionManager, SystemExaminerReviews systemReviews) {
        this.jobs = jobs;
        this.router = router;
        this.systemReviews = systemReviews;
        this.afterCommit = new TransactionTemplate(transactionManager);
        this.afterCommit.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Moves one job on; the job must be in processing. Call inside the transaction that holds it. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void handOver(Ungraded ungraded) {
        if (router.keepsUngradedEssay(ungraded.attemptId())) {
            log.warn("Essay of a placement test or mock exam was not graded: jobId={}, code={}", ungraded.jobId(),
                    ungraded.code());
            jobs.complete(ungraded.jobId(), null, null, clock.instant());
            return;
        }
        log.warn("Essay grading moved to an examiner: jobId={}, code={}", ungraded.jobId(), ungraded.code());
        jobs.fail(ungraded.jobId(), clock.instant());
        if (!systemReviews.coursePolicy(ungraded.submissionId())) {
            systemReviews.essay(ungraded.submissionId(), reason(ungraded.code()));
            router.completeIfGraded(ungraded.attemptId());
        }
    }

    /** The reason an examiner sees on the job. */
    static String reason(String code) {
        return switch (code == null ? "" : code) {
            case "NOT_CONFIGURED" -> "LLM_NOT_CONFIGURED";
            case "DAILY_LIMIT_REACHED" -> "LLM_QUOTA";
            default -> "LLM_FAILED";
        };
    }

    /** Completes the attempt when every essay of it has an outcome. Call inside a transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeAttemptIfGraded(UUID attemptId) {
        router.completeIfGraded(attemptId);
    }

    /** Completes the attempt in its own transaction once the one that is running has committed. */
    public void completeAttemptAfterCommit(UUID attemptId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                afterCommit.executeWithoutResult(status -> completeAttemptIfGraded(attemptId));
            }
        });
    }
}
