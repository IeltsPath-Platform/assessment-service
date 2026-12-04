package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.port.EssayGradingStore.Ungraded;
import com.ieltspath.assessment.application.port.GateEssayJobStore;
import com.ieltspath.assessment.application.usecase.EnqueueGateEssayGradingService;
import com.ieltspath.assessment.application.usecase.GateResultAssembler;
import com.ieltspath.assessment.application.usecase.PlacementGradingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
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
 * answered): a placement test completes the essay without a band, so the result carries no Writing score; a topic,
 * course or official practice test hands the essay to an examiner. The reason on the examiner's job keeps the old labels.
 */
@Component
public class EssayGradingHandOver {
    private static final Logger log = LoggerFactory.getLogger(EssayGradingHandOver.class);

    private final GateEssayJobStore jobs;
    // Looked up when needed: placement grading and the delegation that calls this refer to each other.
    private final ObjectProvider<PlacementGradingService> placement;
    private final ObjectProvider<GateResultAssembler> assembler;
    private final TransactionTemplate afterCommit;
    private final Clock clock = Clock.systemUTC();

    public EssayGradingHandOver(GateEssayJobStore jobs, ObjectProvider<PlacementGradingService> placement,
                                ObjectProvider<GateResultAssembler> assembler,
                                PlatformTransactionManager transactionManager) {
        this.jobs = jobs;
        this.placement = placement;
        this.assembler = assembler;
        this.afterCommit = new TransactionTemplate(transactionManager);
        this.afterCommit.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Moves one job on; the job must be in processing. Call inside the transaction that holds it. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void handOver(Ungraded ungraded) {
        if (placement.getObject().handles(ungraded.attemptId())) {
            log.warn("Placement essay was not graded: jobId={}, code={}", ungraded.jobId(), ungraded.code());
            jobs.complete(ungraded.jobId(), null, null, clock.instant());
            return;
        }
        log.warn("Essay grading moved to an examiner: jobId={}, code={}", ungraded.jobId(), ungraded.code());
        jobs.fail(ungraded.jobId(), clock.instant());
        jobs.enqueueHuman(ungraded.submissionId(), ungraded.userId(),
                EnqueueGateEssayGradingService.humanKey(ungraded.attemptItemId()), reason(ungraded.code()));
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
        if (placement.getObject().handles(attemptId)) placement.getObject().completeIfGraded(attemptId);
        else assembler.getObject().completeIfGraded(attemptId);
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
