package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AssessmentResult;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.entity.AttemptResponse;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.entity.ItemResult;
import com.ieltspath.assessment.domain.entity.SkillScore;
import com.ieltspath.assessment.domain.repository.AssessmentResultRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.repository.AttemptResponseRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.ieltspath.assessment.domain.repository.ItemResultRepository;
import com.ieltspath.assessment.domain.repository.SkillScoreRepository;
import com.ieltspath.assessment.domain.service.PracticeBandEstimator;
import com.ieltspath.assessment.domain.vo.AttemptScope;
import com.ieltspath.assessment.domain.vo.GradingSource;
import com.ieltspath.assessment.domain.vo.Skill;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Grades the Listening and Reading of a submitted mock exam into a {@code DRAFT} result: one item result per objective
 * item and one skill score, with its band, per skill. The result is not completed here. Writing and Speaking are graded
 * by grading-service, and only when all four skills have a band is the result finished and the overall band set. A mock exam
 * writes no mastery, so no completion event leaves from this step.
 */
@Service
public class MockExamGradingService {
    private static final String NO_FEEDBACK = "{}";

    private final AttemptSectionRepository sections;
    private final AttemptItemRepository attemptItems;
    private final AttemptResponseRepository responses;
    private final AssessmentResultRepository results;
    private final ItemResultRepository itemResults;
    private final SkillScoreRepository skillScores;
    private final AutoGradeAttemptService autoGrader;
    private final ObjectMapper json;

    public MockExamGradingService(AttemptSectionRepository sections, AttemptItemRepository attemptItems,
                                  AttemptResponseRepository responses, AssessmentResultRepository results,
                                  ItemResultRepository itemResults, SkillScoreRepository skillScores,
                                  AutoGradeAttemptService autoGrader, ObjectMapper json) {
        this.sections = sections;
        this.attemptItems = attemptItems;
        this.responses = responses;
        this.results = results;
        this.itemResults = itemResults;
        this.skillScores = skillScores;
        this.autoGrader = autoGrader;
        this.json = json;
    }

    /** Idempotent: an attempt that already has a result is left as it is. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void gradeListeningAndReading(AssessmentAttempt attempt) {
        if (results.findLatestByAttemptId(attempt.getId()).isPresent()) return;
        Map<UUID, Skill> skillOfSection = new HashMap<>();
        for (AttemptSection section : sections.findByAttemptId(attempt.getId())) {
            skillOf(section).ifPresent(skill -> skillOfSection.put(section.id(), skill));
        }
        List<AttemptItem> objective = attemptItems.findByAttemptId(attempt.getId()).stream()
                .filter(item -> isListeningOrReading(skillOfSection.get(item.attemptSectionId()))).toList();
        if (objective.isEmpty()) return;

        Map<UUID, AttemptResponse> responseByItem = responses.findByAttemptItemIds(
                        objective.stream().map(AttemptItem::id).toList()).stream()
                .collect(Collectors.toMap(AttemptResponse::attemptItemId, Function.identity()));
        Map<UUID, Long> elapsedByItem = attemptItems.elapsedMsByItemId(objective.stream().map(AttemptItem::id).toList());
        AssessmentResult draft = results.save(new AssessmentResult(UUID.randomUUID(), attempt.getId(), 1,
                AssessmentResult.DRAFT, null, null));

        List<ItemResult> graded = new ArrayList<>(objective.size());
        Map<Skill, double[]> totals = new EnumMap<>(Skill.class);
        for (AttemptItem item : objective) {
            Optional<AnswerSnapshot> answer = AnswerSnapshot.parse(json, item.answerSnapshot());
            // An item that cannot be graded by matching is left out rather than counted against the learner.
            if (answer.isEmpty() || answer.get().maxScore() == null || answer.get().maxScore() <= 0) continue;
            boolean correct = autoGrader.isCorrect(answer.get(), responseByItem.get(item.id()));
            double score = correct ? answer.get().maxScore() : 0.0;
            graded.add(new ItemResult(UUID.randomUUID(), draft.id(), item.id(), score, answer.get().maxScore(), correct,
                    elapsedByItem.get(item.id()), NO_FEEDBACK));
            double[] sum = totals.computeIfAbsent(skillOfSection.get(item.attemptSectionId()), key -> new double[2]);
            sum[0] += score;
            sum[1] += answer.get().maxScore();
        }
        itemResults.saveAll(graded);

        List<SkillScore> scores = new ArrayList<>();
        for (var entry : totals.entrySet()) {
            double raw = entry.getValue()[0];
            double max = entry.getValue()[1];
            Double band = PracticeBandEstimator.estimate(entry.getKey(), AttemptScope.FULL, raw, max).orElse(null);
            scores.add(new SkillScore(UUID.randomUUID(), draft.id(), entry.getKey(), raw, band, GradingSource.AUTO, null));
        }
        skillScores.saveAll(scores);
    }

    private static boolean isListeningOrReading(Skill skill) {
        return skill == Skill.LISTENING || skill == Skill.READING;
    }

    private Optional<Skill> skillOf(AttemptSection section) {
        try {
            return Optional.of(Skill.valueOf(json.readTree(section.snapshot()).path("skill").asText()));
        } catch (Exception unreadable) {
            return Optional.empty();
        }
    }
}