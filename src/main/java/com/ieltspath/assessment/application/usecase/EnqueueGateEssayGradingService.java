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
 * course essays also enter the blind human queue, including explicit blank answers for omissions.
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
    private final AnswerSpecGrader grader = new AnswerSpecGrader();

    public EnqueueGateEssayGradingService(AttemptItemRepository attemptItems, GateEssayJobStore jobs,
                                          AutoGradeAttemptService autoGrader,
                                          PlacementGradingService placementGrading, ObjectMapper json) {
        this.attemptItems = attemptItems;
        this.jobs = jobs;
        this.autoGrader = autoGrader;
        this.placementGrading = placementGrading;
        this.json = json;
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
        Map<UUID, UUID> submitted = jobs.submittedEssays(essays);
        if (attempt.getAttemptType() == AttemptType.COURSE_GATE) {
            jobs.enqueueAi(submitted, attempt.getUserId());
            jobs.enqueueCourseHuman(essays, attempt.getUserId(), submitted);
            // The AI grade of a course test is only a preview for the examiner, who sets the final band.
            delegate(attempt);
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
