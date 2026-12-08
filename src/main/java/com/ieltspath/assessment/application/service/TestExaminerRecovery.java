package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.port.TestExaminerReviewStore;
import com.ieltspath.assessment.application.usecase.GateResultAssembler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Set;

/** Converts unfinishable attached jobs into the shared review queue, without deleting their audit history. */
@Service
public class TestExaminerRecovery {
    private static final Logger log=LoggerFactory.getLogger(TestExaminerRecovery.class);
    private static final Set<String> GATES=Set.of("TOPIC_GATE","COURSE_GATE","OFFICIAL_PRACTICE");
    private final TestExaminerReviewStore store;
    private final SystemExaminerReviews reviews;
    private final GateResultAssembler assembler;
    public TestExaminerRecovery(TestExaminerReviewStore store, SystemExaminerReviews reviews, GateResultAssembler assembler) {
        this.store=store; this.reviews=reviews; this.assembler=assembler;
    }
    @Transactional
    public int run() {
        int moved=0;
        for (var job:store.lockLegacyJobs(100)) {
            if (!GATES.contains(job.attemptType())) {
                log.warn("Attached examiner job left unchanged: jobId={}, attemptType={}",job.jobId(),job.attemptType());
                continue;
            }
            reviews.essay(job.submissionId(),"COURSE_GATE".equals(job.attemptType()) ? "COURSE_GATE_POLICY" : job.reason());
            store.cancelLegacy(job.jobId());
            assembler.completeIfGraded(job.attemptId());
            moved++;
        }
        return moved;
    }
}
