package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.GateEssayJobStore;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.service.AnswerSpecGrader;
import com.ieltspath.assessment.domain.vo.AttemptType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Placement uses its existing grader. Topic and practice essays get free asynchronous LLM jobs;
 * course essays with content also enter the shared examiner queue; omissions earn zero immediately.
 * Objective-only attempts retain deterministic grading.
 */
@Service
public class EnqueueGateEssayGradingService {
    private static final Set<AttemptType> GATES = Set.of(AttemptType.TOPIC_GATE, AttemptType.COURSE_GATE,
            AttemptType.OFFICIAL_PRACTICE);

    private final AttemptItemRepository attemptItems;
    private final GateEssayJobStore jobs;
    private final AutoGradeAttemptService autoGrader;
    private final PlacementGradingService placementGrading;
    private final ObjectMapper json;
    private final com.ieltspath.assessment.application.service.SystemExaminerReviews systemReviews;
    private final GateResultAssembler assembler;
    private final AnswerSpecGrader grader = new AnswerSpecGrader();

    public EnqueueGateEssayGradingService(AttemptItemRepository attemptItems, GateEssayJobStore jobs,
                                          AutoGradeAttemptService autoGrader,
                                          PlacementGradingService placementGrading, ObjectMapper json,
                                          com.ieltspath.assessment.application.service.SystemExaminerReviews systemReviews,
                                          GateResultAssembler assembler) {
        this.attemptItems = attemptItems;
        this.jobs = jobs;
        this.autoGrader = autoGrader;
        this.placementGrading = placementGrading;
        this.json = json;
        this.systemReviews = systemReviews;
        this.assembler = assembler;
    }

    private com.ieltspath.assessment.application.service.EssayGradingDelegation essayGrading;

    /** Hands the queued AI jobs to Learning's essay grader; absent, the local grader takes them. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setEssayGrading(com.ieltspath.assessment.application.service.EssayGradingDelegation essayGrading) {
        this.essayGrading = essayGrading;
    }

    public static String aiKey(UUID attemptItemId) {
        return "gate-essay:" + attemptItemId + ":ai";
    }

    public static String humanKey(UUID attemptItemId) {
        return "gate-essay:" + attemptItemId + ":human";
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueOrGrade(AssessmentAttempt attempt) {
        if (attempt.getAttemptType() == AttemptType.PLACEMENT) {
            placementGrading.onSubmit(attempt);
            return;
        }
        if (!GATES.contains(attempt.getAttemptType())) {
            autoGrader.gradeIfObjective(attempt);
            return;
        }
        List<UUID> essays = new ArrayList<>();
        for (AttemptItem item : attemptItems.findByAttemptId(attempt.getId())) {
            Optional<AnswerSnapshot> answer = AnswerSnapshot.parse(json, item.answerSnapshot());
            if (answer.isEmpty()) {
                autoGrader.gradeIfObjective(attempt);
                return;
            }
            if (answer.get().gradableEssay()) essays.add(item.id());
            else if (!answer.get().autoGradable(grader)) {
                autoGrader.gradeIfObjective(attempt);
                return;
            }
        }
        if (essays.isEmpty()) {
            autoGrader.gradeIfObjective(attempt);
            return;
        }
        Map<UUID, UUID> submitted = new HashMap<>(jobs.submittedEssays(essays));
        submitted.entrySet().removeIf(entry -> !systemReviews.hasContent(entry.getValue()));
        if (attempt.getAttemptType() == AttemptType.COURSE_GATE) {
            jobs.enqueueAi(submitted, attempt.getUserId());
            submitted.values().forEach(submission -> systemReviews.essay(submission, "COURSE_GATE_POLICY"));
            // The AI grade of a course test is only a preview for the examiner, who sets the final band.
            delegate(attempt);
            assembler.completeIfGraded(attempt.getId());
            return;
        }
        if (submitted.isEmpty()) {
            Map<UUID, Boolean> none = new HashMap<>();
            essays.forEach(item -> none.put(item, false));
            autoGrader.grade(attempt, none);
            return;
        }
        jobs.enqueueAi(submitted, attempt.getUserId());
        delegate(attempt);
    }

    private void delegate(AssessmentAttempt attempt) {
        if (essayGrading != null) essayGrading.delegate(attempt);
    }
}
