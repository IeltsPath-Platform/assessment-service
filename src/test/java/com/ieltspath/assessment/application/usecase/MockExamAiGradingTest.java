package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.GateEssayJobStore;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.service.EssayGradingDelegation;
import com.ieltspath.assessment.application.service.SpeakingGradingDelegation;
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
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.domain.vo.AttemptScope;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.GradingSource;
import com.ieltspath.assessment.domain.vo.Skill;
import com.ieltspath.events.assessment.SpeakingGradingRequestedV1;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MockExamAiGradingTest {
    private static final String ESSAY_1 = "{\"answerSpec\":{\"type\":\"ESSAY\",\"passBand\":6.0,\"task\":\"TASK_1\"},\"maxScore\":1}";
    private static final String ESSAY_2 = "{\"answerSpec\":{\"type\":\"ESSAY\",\"passBand\":6.0,\"task\":\"TASK_2\"},\"maxScore\":1}";
    private static final String CHOICE = "{\"answerSpec\":{\"type\":\"CHOICE\",\"correct\":\"A\"},\"maxScore\":1}";

    private final UUID attemptId = UUID.randomUUID();
    private final UUID resultId = UUID.randomUUID();
    private final UUID listening = UUID.randomUUID();
    private final UUID writing = UUID.randomUUID();
    private final UUID speaking = UUID.randomUUID();
    private final AttemptItem listeningItem = item(listening, CHOICE);
    private final AttemptItem task1 = item(writing, ESSAY_1);
    private final AttemptItem task2 = item(writing, ESSAY_2);
    private final AttemptItem speakingItem = item(speaking, CHOICE);

    private AssessmentAttempt attempt;
    private AssessmentResultRepository results;
    private ItemResultRepository itemResults;
    private SkillScoreRepository skillScores;
    private AssessmentResultCompleter completer;
    private GateEssayJobStore jobs;
    private PlacementSpeakingGradeStore speakingGrades;
    private EssayGradingDelegation delegation;
    private AttemptResponseRepository responses;
    private LearnerSubmissionRepository submissions;
    private MockExamAiGrading grading;

    @BeforeEach
    void setUp() {
        attempt = attempt(AttemptStatus.SUBMITTED);
        var attempts = mock(AssessmentAttemptRepository.class);
        when(attempts.findById(attemptId)).thenAnswer(call -> Optional.of(attempt));
        var sections = mock(AttemptSectionRepository.class);
        when(sections.findByAttemptId(attemptId)).thenReturn(List.of(section(listening, "LISTENING", 1),
                section(writing, "WRITING", 3), section(speaking, "SPEAKING", 4)));
        var attemptItems = mock(AttemptItemRepository.class);
        when(attemptItems.findByAttemptId(attemptId)).thenReturn(List.of(listeningItem, task1, task2, speakingItem));
        results = mock(AssessmentResultRepository.class);
        when(results.findLatestForUpdateByAttemptId(attemptId)).thenReturn(Optional.of(draft()));
        itemResults = mock(ItemResultRepository.class);
        when(itemResults.findByResultId(resultId)).thenReturn(List.of(
                new ItemResult(UUID.randomUUID(), resultId, listeningItem.id(), 1.0, 1.0, true, null, "{}")));
        skillScores = mock(SkillScoreRepository.class);
        when(skillScores.findByResultId(resultId)).thenReturn(List.of(
                new SkillScore(UUID.randomUUID(), resultId, Skill.LISTENING, 30.0, 7.0, GradingSource.AUTO, null),
                new SkillScore(UUID.randomUUID(), resultId, Skill.READING, 28.0, 6.0, GradingSource.AUTO, null)));
        completer = mock(AssessmentResultCompleter.class);
        jobs = mock(GateEssayJobStore.class);
        speakingGrades = mock(PlacementSpeakingGradeStore.class);
        delegation = mock(EssayGradingDelegation.class);
        responses = mock(AttemptResponseRepository.class);
        submissions = mock(LearnerSubmissionRepository.class);
        when(submissions.save(any())).thenAnswer(call -> call.getArgument(0));
        grading = new MockExamAiGrading(attempts, sections, attemptItems, results, itemResults, skillScores, completer,
                jobs, speakingGrades, new SpeakingGradingDelegation(speakingGrades, false), delegation, responses, submissions, new ObjectMapper(), 600);
    }

    @Test
    void whenEverySkillIsGradedTheResultGetsFourBandsAndTheirMeanAsTheOverallBand() {
        when(jobs.aiJobs(attemptId)).thenReturn(List.of(job(task1, "6.0"), job(task2, "7.0")));
        when(speakingGrades.find(attemptId)).thenReturn(Optional.of(graded("GRADED", 6.0)));

        assertThat(grading.completeIfGraded(attemptId)).isTrue();

        // Writing is (6.0 x 1 + 7.0 x 2) / 3 = 6.67, so 6.5; the mean of 7.0, 6.0, 6.5 and 6.0 is 6.375, so 6.5.
        assertThat(scoresSaved()).containsOnlyKeys(Skill.WRITING, Skill.SPEAKING);
        assertThat(scoresSaved().get(Skill.WRITING).band()).isEqualTo(6.5);
        assertThat(scoresSaved().get(Skill.WRITING).gradingSource()).isEqualTo(GradingSource.AI);
        assertThat(scoresSaved().get(Skill.SPEAKING).band()).isEqualTo(6.0);
        AssessmentResult completed = completedResult();
        assertThat(completed.overallBand()).isEqualTo(6.5);
        assertThat(completed.partial()).isFalse();
    }

    @Test
    void theEssaysAndTheRecordingsAreNeverJudgedRightOrWrongSoTheyAddNoMastery() {
        when(jobs.aiJobs(attemptId)).thenReturn(List.of(job(task1, "6.0"), job(task2, "7.0")));
        when(speakingGrades.find(attemptId)).thenReturn(Optional.of(graded("GRADED", 6.0)));

        grading.completeIfGraded(attemptId);

        ArgumentCaptor<List<ItemResult>> added = ArgumentCaptor.forClass(List.class);
        verify(itemResults).saveAll(added.capture());
        assertThat(added.getValue()).hasSize(3).allSatisfy(result -> assertThat(result.correct()).isNull());
    }

    @Test
    void aSpeakingGradeThatFailedLeavesNoSpeakingBandAndNoOverallBand() {
        when(jobs.aiJobs(attemptId)).thenReturn(List.of(job(task1, "6.0"), job(task2, "7.0")));
        when(speakingGrades.find(attemptId)).thenReturn(Optional.of(graded("FAILED", null)));

        assertThat(grading.completeIfGraded(attemptId)).isTrue();

        assertThat(scoresSaved()).containsOnlyKeys(Skill.WRITING);
        AssessmentResult completed = completedResult();
        assertThat(completed.overallBand()).isNull();
        assertThat(completed.partial()).isTrue();
    }

    @Test
    void anEssayHandedInButNotGradedLeavesNoWritingBand() {
        when(jobs.aiJobs(attemptId)).thenReturn(List.of(job(task1, "6.0"),
                new GateEssayJobStore.JobState(task2.id(), "COMPLETED", null)));
        when(speakingGrades.find(attemptId)).thenReturn(Optional.of(graded("GRADED", 6.0)));

        grading.completeIfGraded(attemptId);

        assertThat(scoresSaved()).containsOnlyKeys(Skill.SPEAKING);
        assertThat(completedResult().partial()).isTrue();
    }

    @Test
    void partsLeftEmptyAreBandZeroWithoutAnyAiCall() {
        when(jobs.aiJobs(attemptId)).thenReturn(List.of());
        when(speakingGrades.find(attemptId)).thenReturn(Optional.empty());

        assertThat(grading.completeIfGraded(attemptId)).isTrue();

        assertThat(scoresSaved().get(Skill.WRITING).band()).isZero();
        assertThat(scoresSaved().get(Skill.SPEAKING).band()).isZero();
        assertThat(scoresSaved().get(Skill.WRITING).gradingSource()).isEqualTo(GradingSource.AUTO);
        // The mean of 7.0, 6.0, 0 and 0 is 3.25, so 3.5.
        assertThat(completedResult().overallBand()).isEqualTo(3.5);
    }

    @Test
    void nothingIsCompletedWhileTheSpeakingOrAnEssayIsStillWaiting() {
        when(jobs.aiJobs(attemptId)).thenReturn(List.of(job(task1, "6.0"), job(task2, "7.0")));
        when(speakingGrades.find(attemptId)).thenReturn(Optional.of(graded("PENDING", null)));
        assertThat(grading.completeIfGraded(attemptId)).isFalse();

        when(speakingGrades.find(attemptId)).thenReturn(Optional.of(graded("GRADED", 6.0)));
        when(jobs.aiJobs(attemptId)).thenReturn(List.of(job(task1, "6.0"),
                new GateEssayJobStore.JobState(task2.id(), "PROCESSING", null)));
        assertThat(grading.completeIfGraded(attemptId)).isFalse();

        verify(completer, never()).complete(any(), any(), any(), any());
    }

    @Test
    void anExamStillRunningOrAlreadyCompletedIsLeftAlone() {
        attempt = attempt(AttemptStatus.IN_PROGRESS);
        assertThat(grading.completeIfGraded(attemptId)).isFalse();

        attempt = attempt(AttemptStatus.SUBMITTED);
        when(results.findLatestForUpdateByAttemptId(attemptId)).thenReturn(Optional.of(
                new AssessmentResult(resultId, attemptId, 1, AssessmentResult.COMPLETED, 6.5, Instant.now())));
        assertThat(grading.completeIfGraded(attemptId)).isFalse();

        verify(completer, never()).complete(any(), any(), any(), any());
    }

    @Test
    void handedInEssaysAndRecordingsAreSentToLearningAndTheResultWaitsForThem() {
        when(jobs.submittedEssays(anyCollection())).thenReturn(Map.of(task2.id(), UUID.randomUUID()));
        when(speakingGrades.recordings(attemptId, attempt.getUserId())).thenReturn(List.of(
                new PlacementSpeakingGradeStore.RecordingItem(speakingItem.id(), 1, 1, "Describe a town.", "speaking/u/a.webm")));

        grading.onSubmit(attempt);

        verify(jobs).enqueueAi(any(), any());
        verify(delegation).delegate(attempt);
        verify(speakingGrades).enqueue(any(SpeakingGradingRequestedV1.class), any());
        verify(completer, never()).complete(any(), any(), any(), any());
    }

    @Test
    void anEssayLeftUnsentButSavedAsADraftIsGradedAsWritten() {
        var handedIn = UUID.randomUUID();
        when(jobs.submittedEssays(anyCollection())).thenReturn(Map.of(task2.id(), handedIn));
        when(responses.findByAttemptItemIds(List.of(task1.id()))).thenReturn(List.of(response(task1,
                "{\"answer\":\"{\\\"parts\\\":[\\\"The chart shows...\\\",\\\"\\\",\\\"  Overall, sales rose.  \\\",\\\"\\\"]}\"}")));
        when(speakingGrades.recordings(attemptId, attempt.getUserId())).thenReturn(List.of());

        grading.onSubmit(attempt);

        ArgumentCaptor<LearnerSubmission> saved = ArgumentCaptor.forClass(LearnerSubmission.class);
        verify(submissions).save(saved.capture());
        assertThat(saved.getValue().textPayload()).isEqualTo("The chart shows...\n\nOverall, sales rose.");
        assertThat(saved.getValue().attemptItemId()).isEqualTo(task1.id());
        ArgumentCaptor<Map<UUID, UUID>> queued = ArgumentCaptor.forClass(Map.class);
        verify(jobs).enqueueAi(queued.capture(), any());
        assertThat(queued.getValue()).containsEntry(task2.id(), handedIn).containsKey(task1.id());
    }

    @Test
    void anEmptyDraftIsNotSentForGrading() {
        when(jobs.submittedEssays(anyCollection())).thenReturn(Map.of());
        when(responses.findByAttemptItemIds(anyCollection())).thenReturn(List.of(
                response(task1, "{\"answer\":\"{\\\"parts\\\":[\\\" \\\",\\\"\\\",\\\"\\\",\\\"\\\"]}\"}")));
        when(speakingGrades.recordings(attemptId, attempt.getUserId())).thenReturn(List.of());
        when(jobs.aiJobs(attemptId)).thenReturn(List.of());
        when(speakingGrades.find(attemptId)).thenReturn(Optional.empty());

        grading.onSubmit(attempt);

        verify(submissions, never()).save(any());
        verify(delegation, never()).delegate(any());
    }

    @Test
    void anEssayHandedInBlankIsNotReplacedByAnOlderDraft() {
        when(jobs.submittedEssays(anyCollection())).thenReturn(Map.of(task2.id(), UUID.randomUUID()));
        when(jobs.itemsWithEssayHandIn(List.of(task1.id()))).thenReturn(java.util.Set.of(task1.id()));
        when(speakingGrades.recordings(attemptId, attempt.getUserId())).thenReturn(List.of());

        grading.onSubmit(attempt);

        verify(submissions, never()).save(any());
    }

    @Test
    void anExamWithNothingToGradeIsCompletedAtOnce() {
        when(jobs.submittedEssays(anyCollection())).thenReturn(Map.of());
        when(speakingGrades.recordings(attemptId, attempt.getUserId())).thenReturn(List.of());
        when(jobs.aiJobs(attemptId)).thenReturn(List.of());
        when(speakingGrades.find(attemptId)).thenReturn(Optional.empty());

        grading.onSubmit(attempt);

        verify(delegation, never()).delegate(any());
        verify(completer).complete(any(), any(), any(), any());
    }

    private static AttemptResponse response(AttemptItem item, String payload) {
        return new AttemptResponse(UUID.randomUUID(), item.id(), payload, 1, 1, Instant.now(), null);
    }

    private Map<Skill, SkillScore> scoresSaved() {
        ArgumentCaptor<List<SkillScore>> saved = ArgumentCaptor.forClass(List.class);
        verify(skillScores).saveAll(saved.capture());
        return saved.getValue().stream().collect(Collectors.toMap(SkillScore::skill, score -> score));
    }

    private AssessmentResult completedResult() {
        ArgumentCaptor<AssessmentResult> result = ArgumentCaptor.forClass(AssessmentResult.class);
        verify(completer).complete(any(), result.capture(), any(), any());
        return result.getValue();
    }

    private GateEssayJobStore.JobState job(AttemptItem essay, String band) {
        return new GateEssayJobStore.JobState(essay.id(), "COMPLETED", new BigDecimal(band));
    }

    private static PlacementSpeakingGradeStore.Grade graded(String status, Double band) {
        return new PlacementSpeakingGradeStore.Grade(status, band, null, null, null, null);
    }

    private AssessmentResult draft() {
        return new AssessmentResult(resultId, attemptId, 1, AssessmentResult.DRAFT, null, null);
    }

    private AttemptItem item(UUID section, String answerSnapshot) {
        return new AttemptItem(UUID.randomUUID(), section, UUID.randomUUID(), 1, "{}", answerSnapshot, "[]");
    }

    private AttemptSection section(UUID id, String skill, int order) {
        return new AttemptSection(id, attemptId, UUID.randomUUID(), order, "{\"skill\":\"" + skill + "\"}", null, null, null);
    }

    private AssessmentAttempt attempt(AttemptStatus status) {
        Instant now = Instant.now();
        return new AssessmentAttempt(attemptId, UUID.randomUUID(), UUID.randomUUID(), AttemptType.MOCK, AttemptMode.TIMED,
                AttemptChannel.WEB, status, now, now, null, 0, now, now, null, UUID.randomUUID(),
                AttemptScope.FULL, null, null);
    }
}
