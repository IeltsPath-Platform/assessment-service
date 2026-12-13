package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.GateEssayJobStore;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.port.MockExaminerStore;
import com.ieltspath.assessment.application.service.EssayGradingDelegation;
import com.ieltspath.assessment.application.service.SystemExaminerReviews;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AssessmentResult;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.entity.AttemptResponse;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.entity.ItemResult;
import com.ieltspath.assessment.domain.entity.LearnerSubmission;
import com.ieltspath.assessment.domain.entity.SkillScore;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AssessmentResultRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.repository.AttemptResponseRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.ieltspath.assessment.domain.repository.ItemResultRepository;
import com.ieltspath.assessment.domain.repository.LearnerSubmissionRepository;
import com.ieltspath.assessment.domain.repository.SkillScoreRepository;
import com.ieltspath.assessment.domain.service.PlacementBandCalculator;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.GradingJobStatus;
import com.ieltspath.assessment.domain.vo.GradingSource;
import com.ieltspath.assessment.domain.vo.Skill;
import com.ieltspath.assessment.domain.vo.SubmissionStatus;
import com.ieltspath.events.assessment.SpeakingGradingRequestedV1;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The Writing and Speaking of a submitted mock exam. {@link #onSubmit} sends the essays and the recordings the learner
 * handed in (or, for an essay that was not handed in, its last saved draft) to Learning for AI grading; {@link #completeIfGraded} runs after each answer and, once nothing is waiting,
 * adds the two skills to the draft result {@link MockExamGradingService} began, sets the overall band and completes it.
 *
 * <p>A part left empty is band 0 without an AI call. A part that was handed in but could not be graded leaves its skill
 * without a band and is sent to an examiner. Only a missing skill that cannot be sent refunds the fee and releases the
 * attempt's 24-hour slot. The essays and recordings are not judged right or wrong, so the
 * exam's Writing and Speaking add no mastery evidence.
 */
@Service
public class MockExamAiGrading {
    private static final String NO_FEEDBACK = "{}";

    private final AssessmentAttemptRepository attempts;
    private final AttemptSectionRepository sections;
    private final AttemptItemRepository attemptItems;
    private final AssessmentResultRepository results;
    private final ItemResultRepository itemResults;
    private final SkillScoreRepository skillScores;
    private final AssessmentResultCompleter completer;
    private final GateEssayJobStore jobs;
    private final PlacementSpeakingGradeStore speakingGrades;
    private final EssayGradingDelegation essayDelegation;
    private final AttemptResponseRepository responses;
    private final LearnerSubmissionRepository submissions;
    private final ObjectMapper json;
    private final long speakingTimeoutSeconds;
    private SystemExaminerReviews examinerReviews;
    private MockExaminerStore reviewStore;

    @org.springframework.beans.factory.annotation.Autowired
    void setExaminerReviews(SystemExaminerReviews examinerReviews, MockExaminerStore reviewStore) {
        this.examinerReviews = examinerReviews;
        this.reviewStore = reviewStore;
    }

    public MockExamAiGrading(AssessmentAttemptRepository attempts, AttemptSectionRepository sections,
                             AttemptItemRepository attemptItems, AssessmentResultRepository results,
                             ItemResultRepository itemResults, SkillScoreRepository skillScores,
                             AssessmentResultCompleter completer, GateEssayJobStore jobs,
                             PlacementSpeakingGradeStore speakingGrades, EssayGradingDelegation essayDelegation,
                             AttemptResponseRepository responses, LearnerSubmissionRepository submissions,
                             ObjectMapper json,
                             @Value("${assessment.mock.speaking-timeout-seconds:600}") long speakingTimeoutSeconds) {
        this.responses = responses;
        this.submissions = submissions;
        this.attempts = attempts;
        this.sections = sections;
        this.attemptItems = attemptItems;
        this.results = results;
        this.itemResults = itemResults;
        this.skillScores = skillScores;
        this.completer = completer;
        this.jobs = jobs;
        this.speakingGrades = speakingGrades;
        this.essayDelegation = essayDelegation;
        this.json = json;
        this.speakingTimeoutSeconds = speakingTimeoutSeconds;
    }

    public boolean handles(UUID attemptId) {
        return attempts.findById(attemptId).map(a -> a.getAttemptType() == AttemptType.MOCK).orElse(false);
    }

    /** Sends what the learner handed in for AI grading, or completes the result at once when there is nothing to grade. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void onSubmit(AssessmentAttempt attempt) {
        List<UUID> essayItems = attemptItems.findByAttemptId(attempt.getId()).stream()
                .filter(item -> AnswerSnapshot.parse(json, item.answerSnapshot())
                        .filter(AnswerSnapshot::gradableEssay).isPresent())
                .map(AttemptItem::id).toList();
        Map<UUID, UUID> submitted = withSavedDrafts(attempt, essayItems, jobs.submittedEssays(essayItems));
        var recordings = speakingGrades.recordings(attempt.getId(), attempt.getUserId());
        if (!recordings.isEmpty()) {
            Instant now = Instant.now();
            var items = recordings.stream().map(item -> new SpeakingGradingRequestedV1.Item(item.attemptItemId(),
                    item.partNo(), item.questionNo(), item.question(), item.objectKey())).toList();
            speakingGrades.enqueue(new SpeakingGradingRequestedV1(UUID.randomUUID(), SpeakingGradingRequestedV1.EVENT_TYPE,
                    now, SpeakingGradingRequestedV1.SOURCE,
                    new SpeakingGradingRequestedV1.Data(attempt.getId(), attempt.getUserId(), items)),
                    now.plusSeconds(speakingTimeoutSeconds));
        }
        if (!submitted.isEmpty()) {
            jobs.enqueueAi(submitted, attempt.getUserId());
            essayDelegation.delegate(attempt);
        }
        if (submitted.isEmpty() && recordings.isEmpty()) completeIfGraded(attempt.getId());
    }

    /**
     * An essay the learner was still typing when the time ran out is graded as written: when the browser could not hand it
     * in (the connection dropped, the tab was closed), the last saved draft takes its place, as the paper of a real test is
     * collected whatever stage it is at. An item with a hand-in, or with an empty draft, is left as it is.
     */
    private Map<UUID, UUID> withSavedDrafts(AssessmentAttempt attempt, List<UUID> essayItems, Map<UUID, UUID> handedIn) {
        List<UUID> notGradable = essayItems.stream().filter(id -> !handedIn.containsKey(id)).toList();
        if (notGradable.isEmpty()) return handedIn;
        // An essay handed in blank stays blank: an older draft must not be graded in its place.
        var handedInBlank = jobs.itemsWithEssayHandIn(notGradable);
        List<UUID> missing = notGradable.stream().filter(id -> !handedInBlank.contains(id)).toList();
        if (missing.isEmpty()) return handedIn;
        Map<UUID, UUID> all = new HashMap<>(handedIn);
        Instant now = Instant.now();
        for (AttemptResponse response : responses.findByAttemptItemIds(missing)) {
            String essay = DraftEssay.text(json, response.payload());
            if (essay.isBlank()) continue;
            String key = "mock-writing-draft-" + response.attemptItemId();
            LearnerSubmission saved = submissions.findByUserIdAndSubmissionKey(attempt.getUserId(), key)
                    .orElseGet(() -> submissions.save(new LearnerSubmission(UUID.randomUUID(), attempt.getUserId(),
                            response.attemptItemId(), "{}", Skill.WRITING, essay, null, SubmissionStatus.SUBMITTED, key, now)));
            all.put(response.attemptItemId(), saved.id());
        }
        return all;
    }

    /** @return true when this call completed the result. */
    @Transactional
    public boolean completeIfGraded(UUID attemptId) {
        // The essays and the Speaking often answer together; only one of them may complete the result.
        results.lockForAttempt(attemptId);
        AssessmentAttempt attempt = attempts.findById(attemptId).orElse(null);
        if (attempt == null || attempt.getAttemptType() != AttemptType.MOCK
                || attempt.getStatus() == AttemptStatus.IN_PROGRESS) {
            return false;
        }
        AssessmentResult draft = results.findLatestForUpdateByAttemptId(attemptId)
                .filter(AssessmentResult::isGradable).orElse(null);
        if (draft == null) return false;
        PlacementSpeakingGradeStore.Grade speaking = speakingGrades.find(attemptId).orElse(null);
        if (speaking != null && "PENDING".equals(speaking.status())) return false;
        List<GateEssayJobStore.JobState> states = jobs.aiJobs(attemptId);
        if (states.stream().anyMatch(state -> !GradingJobStatus.COMPLETED.name().equals(state.status()))) return false;
        finish(attempt, draft, states, speaking);
        return true;
    }

    private void finish(AssessmentAttempt attempt, AssessmentResult draft, List<GateEssayJobStore.JobState> essays,
                        PlacementSpeakingGradeStore.Grade speaking) {
        if (examinerReviews != null) {
            essays.stream().filter(state -> state.hasContent() && state.band() == null)
                    .forEach(state -> examinerReviews.essay(state.submissionId(), "LLM_FAILED"));
            if (speaking != null && "FAILED".equals(speaking.status())
                    && !"RECORDING_UNAVAILABLE".equals(speaking.failureCode()) && !"NO_SPEECH".equals(speaking.failureCode())) {
                examinerReviews.speaking(attempt, speaking.failureCode());
            }
        }
        List<AttemptItem> items = attemptItems.findByAttemptId(attempt.getId());
        Map<UUID, Skill> skillBySection = sections.findByAttemptId(attempt.getId()).stream()
                .collect(Collectors.toMap(AttemptSection::id, this::skillOf));
        Map<UUID, ItemResult> existing = itemResults.findByResultId(draft.id()).stream()
                .collect(Collectors.toMap(ItemResult::attemptItemId, Function.identity()));
        Map<UUID, BigDecimal> essayBands = new HashMap<>();
        essays.stream().filter(state -> state.band() != null)
                .forEach(state -> essayBands.put(state.attemptItemId(), state.band()));
        // An essay that was handed in but has no band could not be graded; one never handed in is simply empty.
        var sentEssays = essays.stream().filter(GateEssayJobStore.JobState::hasContent)
                .map(GateEssayJobStore.JobState::attemptItemId).collect(Collectors.toSet());

        List<ItemResult> added = new ArrayList<>();
        List<ItemResult> all = new ArrayList<>(items.size());
        double[] writing = new double[2];
        boolean writingUngraded = false;
        for (AttemptItem item : items) {
            ItemResult known = existing.get(item.id());
            if (known != null) {
                all.add(known);
                continue;
            }
            AnswerSnapshot answer = AnswerSnapshot.parse(json, item.answerSnapshot()).orElse(null);
            double max = answer != null && answer.maxScore() != null && answer.maxScore() > 0 ? answer.maxScore() : 1.0;
            Skill skill = skillBySection.get(item.attemptSectionId());
            double score = 0.0;
            if (skill == Skill.WRITING) {
                BigDecimal band = essayBands.get(item.id());
                double weight = PlacementBandCalculator.writingTaskWeight(
                        answer == null || answer.answerSpec() == null ? null : answer.answerSpec().get("task"));
                if (band != null) {
                    writing[0] += band.doubleValue() * weight;
                    score = answer != null && answer.passBand() != null && band.compareTo(answer.passBand()) >= 0 ? max : 0.0;
                } else if (sentEssays.contains(item.id())) {
                    writingUngraded = true;
                }
                writing[1] += weight;
            } else if (skill == Skill.SPEAKING && speaking != null && "GRADED".equals(speaking.status())) {
                score = max;
            }
            // Never judged right or wrong: the essays and recordings write no mastery evidence.
            ItemResult graded = new ItemResult(UUID.randomUUID(), draft.id(), item.id(), score, max, null, null, NO_FEEDBACK);
            added.add(graded);
            all.add(graded);
        }

        Map<Skill, Double> bands = new EnumMap<>(Skill.class);
        skillScores.findByResultId(draft.id()).stream().filter(score -> score.band() != null)
                .forEach(score -> bands.put(score.skill(), score.band()));
        List<SkillScore> newScores = new ArrayList<>();
        if (writing[1] > 0 && !writingUngraded) {
            // The mean of one value, rounded to the nearest half band the way every skill band is.
            double band = PlacementBandCalculator.overallBand(List.of(writing[0] / writing[1]));
            bands.put(Skill.WRITING, band);
            newScores.add(new SkillScore(UUID.randomUUID(), draft.id(), Skill.WRITING, null, band,
                    essayBands.isEmpty() ? GradingSource.AUTO : GradingSource.AI, null));
        }
        boolean graded = speaking != null && "GRADED".equals(speaking.status());
        boolean silent = speaking != null && "FAILED".equals(speaking.status()) && "NO_SPEECH".equals(speaking.failureCode());
        if (graded || silent || speaking == null && hasSpeaking(skillBySection)) {
            double band = graded ? speaking.band() : 0.0;
            bands.put(Skill.SPEAKING, band);
            newScores.add(new SkillScore(UUID.randomUUID(), draft.id(), Skill.SPEAKING, null, band,
                    graded ? GradingSource.AI : GradingSource.AUTO, null));
        }
        boolean complete = bands.keySet().containsAll(List.of(Skill.values()));
        Double overall = complete ? PlacementBandCalculator.overallBand(bands.values()) : null;
        var pending = reviewStore == null ? java.util.Set.<Skill>of() : reviewStore.reviews(attempt.getId()).stream()
                .filter(MockExaminerStore.Review::open).map(review -> Skill.valueOf(review.skill())).collect(Collectors.toSet());
        boolean refundable = !complete && java.util.Arrays.stream(Skill.values())
                .anyMatch(skill -> !bands.containsKey(skill) && !pending.contains(skill));

        skillScores.saveAll(newScores);
        itemResults.saveAll(added);
        AssessmentResult updated = new AssessmentResult(draft.id(), draft.attemptId(), draft.resultVersion(),
                draft.status(), overall, draft.completedAt(), null, null, !complete, refundable);
        completer.complete(attempt, updated, items, all);
    }

    private static boolean hasSpeaking(Map<UUID, Skill> skillBySection) {
        return skillBySection.containsValue(Skill.SPEAKING);
    }

    private Skill skillOf(AttemptSection section) {
        try {
            JsonNode node = json.readTree(section.snapshot());
            return Skill.valueOf(node.path("skill").asText());
        } catch (Exception exception) {
            throw new IllegalStateException("Mock exam section " + section.id() + " has no usable skill", exception);
        }
    }
}
