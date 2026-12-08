package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.GateEssayJobStore;
import com.ieltspath.assessment.application.port.MockExaminerStore;
import com.ieltspath.assessment.application.port.MockExaminerCreditIntents;
import com.ieltspath.assessment.domain.entity.AssessmentResult;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.entity.ItemResult;
import com.ieltspath.assessment.domain.entity.SkillScore;
import com.ieltspath.assessment.domain.repository.AssessmentResultRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.ieltspath.assessment.domain.repository.ItemResultRepository;
import com.ieltspath.assessment.domain.repository.SkillScoreRepository;
import com.ieltspath.assessment.domain.service.PlacementBandCalculator;
import com.ieltspath.assessment.domain.vo.GradingSource;
import com.ieltspath.assessment.domain.vo.Skill;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Puts an examiner's bands into a mock exam's result. Once no review of a skill is still open and at least one was graded,
 * the next result version is written: that skill carries the examiner's band, whether higher or lower than the AI's, and
 * the overall band is worked out again. A Writing essay whose review was cancelled keeps its AI band. Nothing is
 * announced to Learning: a mock exam writes no mastery from Writing or Speaking.
 */
@Service
public class MockExaminerResultService {
    private final MockExaminerStore store;
    private final AssessmentResultRepository results;
    private final SkillScoreRepository skillScores;
    private final ItemResultRepository itemResults;
    private final AttemptItemRepository attemptItems;
    private final AttemptSectionRepository sections;
    private final GateEssayJobStore jobs;
    private final ObjectMapper json;
    private final MockExaminerCreditIntents creditIntents;

    public MockExaminerResultService(MockExaminerStore store, AssessmentResultRepository results,
                                     SkillScoreRepository skillScores, ItemResultRepository itemResults,
                                     AttemptItemRepository attemptItems, AttemptSectionRepository sections,
                                     GateEssayJobStore jobs, ObjectMapper json, MockExaminerCreditIntents creditIntents) {
        this.store = store;
        this.results = results;
        this.skillScores = skillScores;
        this.itemResults = itemResults;
        this.attemptItems = attemptItems;
        this.sections = sections;
        this.jobs = jobs;
        this.json = json;
        this.creditIntents = creditIntents;
    }

    /** @return true when the review belongs to a mock exam, which Learning must then not be told about. */
    @Transactional
    public boolean onReviewFinished(UUID reviewSubmissionId) {
        var target = store.targetOf(reviewSubmissionId);
        target.ifPresent(mock -> apply(mock.attemptId(), Skill.valueOf(mock.skill())));
        return target.isPresent();
    }

    /** Reviews the system closed: the results of the mock exams among them are settled. */
    @Transactional
    public void onJobsClosed(List<UUID> jobIds) {
        store.targetsOfJobs(jobIds).forEach(mock -> {
            store.reviews(mock.attemptId()).stream().filter(review -> "CANCELLED".equals(review.jobStatus()))
                    .filter(review -> review.creditKey() != null)
                    .forEach(review -> creditIntents.refundPending(review.creditKey()));
            apply(mock.attemptId(), Skill.valueOf(mock.skill()));
        });
    }

    @Transactional
    public void apply(UUID attemptId, Skill skill) {
        // Both Writing reviews can finish at the same moment; only one of them writes the new version.
        results.lockForAttempt(attemptId);
        List<MockExaminerStore.Review> reviews = store.reviews(attemptId).stream()
                .filter(review -> skill.name().equals(review.skill())).toList();
        if (reviews.stream().anyMatch(MockExaminerStore.Review::open)) return;
        List<MockExaminerStore.Review> graded = reviews.stream().filter(review -> review.band() != null).toList();
        if (graded.isEmpty()) return;
        AssessmentResult previous = results.findLatestCompletedByAttemptId(attemptId).orElse(null);
        if (previous == null) return;
        List<SkillScore> scores = skillScores.findByResultId(previous.id());
        double band = skill == Skill.WRITING ? writingBand(attemptId, graded) : graded.getFirst().band().doubleValue();
        boolean already = scores.stream().anyMatch(score -> score.skill() == skill
                && score.gradingSource() == GradingSource.HUMAN && score.band() != null && score.band() == band);
        if (already) return;

        Map<Skill, Double> bands = new EnumMap<>(Skill.class);
        scores.stream().filter(score -> score.band() != null).forEach(score -> bands.put(score.skill(), score.band()));
        bands.put(skill, band);
        boolean complete = bands.keySet().containsAll(List.of(Skill.values()));
        Double overall = complete ? PlacementBandCalculator.overallBand(bands.values()) : null;

        AssessmentResult draft = results.save(new AssessmentResult(UUID.randomUUID(), attemptId,
                previous.resultVersion() + 1, AssessmentResult.DRAFT, overall, null, null, null, !complete, previous.refundable()));
        List<SkillScore> copied = new ArrayList<>();
        for (SkillScore score : scores) {
            if (score.skill() == skill) continue;
            copied.add(new SkillScore(UUID.randomUUID(), draft.id(), score.skill(), score.rawScore(), score.band(),
                    score.gradingSource(), score.feedbackRevisionId()));
        }
        copied.add(new SkillScore(UUID.randomUUID(), draft.id(), skill, null, band, GradingSource.HUMAN, null));
        skillScores.saveAll(copied);
        itemResults.saveAll(itemResults.findByResultId(previous.id()).stream()
                .map(item -> new ItemResult(UUID.randomUUID(), draft.id(), item.attemptItemId(), item.score(),
                        item.maxScore(), item.correct(), item.durationMilliseconds(), item.feedbackSnapshot()))
                .toList());
        results.save(draft.complete(Instant.now()));
    }

    /** Task 2 weighs twice Task 1; a task never handed in counts as band 0, as in the AI grading. */
    private double writingBand(UUID attemptId, List<MockExaminerStore.Review> graded) {
        Map<UUID, BigDecimal> bandByItem = jobs.aiJobs(attemptId).stream().filter(state -> state.band() != null)
                .collect(Collectors.toMap(GateEssayJobStore.JobState::attemptItemId, GateEssayJobStore.JobState::band,
                        (first, second) -> second));
        graded.forEach(review -> bandByItem.put(review.attemptItemId(), review.band()));
        Map<UUID, AttemptSection> sectionById = sections.findByAttemptId(attemptId).stream()
                .collect(Collectors.toMap(AttemptSection::id, Function.identity()));
        double sum = 0;
        double weights = 0;
        for (AttemptItem item : attemptItems.findByAttemptId(attemptId)) {
            if (!isWriting(sectionById.get(item.attemptSectionId()))) continue;
            double weight = PlacementBandCalculator.writingTaskWeight(task(item));
            BigDecimal band = bandByItem.get(item.id());
            if (band != null) sum += band.doubleValue() * weight;
            weights += weight;
        }
        return PlacementBandCalculator.overallBand(List.of(weights == 0 ? 0 : sum / weights));
    }

    private boolean isWriting(AttemptSection section) {
        return section != null && Skill.WRITING.name().equals(read(section.snapshot()).path("skill").asText());
    }

    private String task(AttemptItem item) {
        JsonNode task = read(item.answerSnapshot()).path("answerSpec").path("task");
        return task.isTextual() ? task.asText() : null;
    }

    private JsonNode read(String snapshot) {
        try {
            return json.readTree(snapshot);
        } catch (Exception exception) {
            throw new IllegalStateException("A stored mock exam snapshot is not valid JSON", exception);
        }
    }
}
