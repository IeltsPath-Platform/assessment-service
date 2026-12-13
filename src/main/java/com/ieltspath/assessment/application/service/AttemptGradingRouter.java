package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.usecase.GateResultAssembler;
import com.ieltspath.assessment.application.usecase.MockExamAiGrading;
import com.ieltspath.assessment.application.usecase.PlacementGradingService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Finishes an attempt once the answers it waited for have arrived, whichever kind of attempt it is: a placement test and
 * a mock exam are completed by their own grading, every other test by the gate assembler. Those services are looked up
 * when needed because the essay delegation that calls this is also what they call.
 */
@Component
public class AttemptGradingRouter {
    private final ObjectProvider<PlacementGradingService> placement;
    private final ObjectProvider<MockExamAiGrading> mock;
    private final ObjectProvider<GateResultAssembler> assembler;

    public AttemptGradingRouter(ObjectProvider<PlacementGradingService> placement, ObjectProvider<MockExamAiGrading> mock,
                                ObjectProvider<GateResultAssembler> assembler) {
        this.placement = placement;
        this.mock = mock;
        this.assembler = assembler;
    }

    /** True for an attempt whose essay that nobody graded is completed without a band instead of going to an examiner. */
    public boolean keepsUngradedEssay(UUID attemptId) {
        return placement.getObject().handles(attemptId) || mock.getObject().handles(attemptId);
    }

    /** True for a placement test: the learner hears once, when its result has every skill, not per finished review. */
    public boolean isPlacement(UUID attemptId) {
        return placement.getObject().handles(attemptId);
    }

    /** @return true when this call completed the result. */
    @Transactional
    public boolean completeIfGraded(UUID attemptId) {
        if (mock.getObject().handles(attemptId)) return mock.getObject().completeIfGraded(attemptId);
        if (placement.getObject().handles(attemptId)) return placement.getObject().completeIfGraded(attemptId);
        return assembler.getObject().completeIfGraded(attemptId);
    }
}
