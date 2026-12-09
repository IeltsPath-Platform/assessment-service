package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.port.TestExaminerReviewStore;
import com.ieltspath.assessment.application.usecase.GateResultAssembler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Set;

/** Converts unfinishable attached jobs into the shared review queue, without deleting their audit history. */
@Service
public class TestExaminerRecovery {
    private static final Logger log=LoggerFactory.getLogger(TestExaminerRecovery.class);
    private static final Set<String> GATES=Set.of("TOPIC_GATE","COURSE_GATE","OFFICIAL_PRACTICE");
    private final TestExaminerReviewStore store;
    private final SystemExaminerReviews reviews;
    private final GateResultAssembler assembler;
    private final TransactionTemplate perJob;
    public TestExaminerRecovery(TestExaminerReviewStore store, SystemExaminerReviews reviews,
                                GateResultAssembler assembler, PlatformTransactionManager transactions) {
        this.store=store; this.reviews=reviews; this.assembler=assembler;
        this.perJob = new TransactionTemplate(transactions);
        this.perJob.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    public int run() {
        int moved=0;
        for (var jobId : store.legacyJobIds(100)) {
            try {
                boolean converted = Boolean.TRUE.equals(perJob.execute(tx -> {
                    var job = store.lockLegacyJob(jobId).orElse(null);
                    if (job == null) return false;
                    if (!GATES.contains(job.attemptType())) {
                        log.warn("Attached examiner job left unchanged: jobId={}, errorType=UnsupportedAttemptType", jobId);
                        return false;
                    }
                    reviews.essay(job.submissionId(), "COURSE_GATE".equals(job.attemptType()) ? "COURSE_GATE_POLICY" : job.reason());
                    store.cancelLegacy(jobId);
                    assembler.completeIfGraded(job.attemptId());
                    return true;
                }));
                if (converted) moved++;
            } catch (RuntimeException error) {
                log.warn("Attached examiner job left unchanged: jobId={}, errorType={}", jobId, error.getClass().getSimpleName());
            }
        }
        return moved;
    }
}
