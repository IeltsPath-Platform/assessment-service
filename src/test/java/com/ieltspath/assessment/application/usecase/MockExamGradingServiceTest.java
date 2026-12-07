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
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.domain.vo.AttemptScope;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.GradingSource;
import com.ieltspath.assessment.domain.vo.Skill;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MockExamGradingServiceTest {
    private static final String CHOICE = "{\"answerSpec\":{\"type\":\"CHOICE\",\"correct\":\"A\"},\"maxScore\":1}";
    private final UUID attemptId = UUID.randomUUID();
    private final UUID listening = UUID.randomUUID();
    private final UUID reading = UUID.randomUUID();
    private final UUID writing = UUID.randomUUID();
    private final List<AttemptItem> items = new ArrayList<>();
    private final List<AttemptResponse> answers = new ArrayList<>();
    private AssessmentResultRepository results;
    private ItemResultRepository itemResults;
    private SkillScoreRepository skillScores;
    private MockExamGradingService service;

    @BeforeEach
    void setUp() {
        var sections = mock(AttemptSectionRepository.class);
        when(sections.findByAttemptId(attemptId)).thenReturn(List.of(section(listening, "LISTENING", 1),
                section(reading, "READING", 2), section(writing, "WRITING", 3)));
        var attemptItems = mock(AttemptItemRepository.class);
        when(attemptItems.findByAttemptId(attemptId)).thenAnswer(call -> List.copyOf(items));
        when(attemptItems.elapsedMsByItemId(anyCollection())).thenReturn(java.util.Map.of());
        var responses = mock(AttemptResponseRepository.class);
        when(responses.findByAttemptItemIds(anyCollection())).thenAnswer(call -> List.copyOf(answers));
        results = mock(AssessmentResultRepository.class);
        when(results.findLatestByAttemptId(attemptId)).thenReturn(Optional.empty());
        when(results.save(any())).thenAnswer(call -> call.getArgument(0));
        itemResults = mock(ItemResultRepository.class);
        skillScores = mock(SkillScoreRepository.class);
        var json = new ObjectMapper();
        var autoGrader = new AutoGradeAttemptService(null, null, null, null, null, null, null, json, null);
        service = new MockExamGradingService(sections, attemptItems, responses, results, itemResults, skillScores,
                autoGrader, json);
    }

    @Test
    void listeningAndReadingGetTheirOwnBandsFromTheirRawScores() {
        for (int i = 0; i < 4; i++) answer(listening, i < 3 ? "A" : "B");
        answer(reading, "A");
        answer(reading, "C");

        service.gradeListeningAndReading(attempt());

        ArgumentCaptor<List<SkillScore>> saved = ArgumentCaptor.forClass(List.class);
        verify(skillScores).saveAll(saved.capture());
        var bySkill = saved.getValue().stream().collect(java.util.stream.Collectors.toMap(SkillScore::skill, s -> s));
        assertThat(bySkill).containsOnlyKeys(Skill.LISTENING, Skill.READING);
        assertThat(bySkill.get(Skill.LISTENING).rawScore()).isEqualTo(3.0);
        assertThat(bySkill.get(Skill.LISTENING).band()).isEqualTo(7.0);
        assertThat(bySkill.get(Skill.READING).rawScore()).isEqualTo(1.0);
        assertThat(bySkill.get(Skill.READING).band()).isEqualTo(5.5);
        assertThat(bySkill.get(Skill.READING).gradingSource()).isEqualTo(GradingSource.AUTO);
    }

    @Test
    void theResultStaysADraftForTheSkillsGradedLater() {
        answer(listening, "A");

        service.gradeListeningAndReading(attempt());

        ArgumentCaptor<AssessmentResult> result = ArgumentCaptor.forClass(AssessmentResult.class);
        verify(results).save(result.capture());
        assertThat(result.getValue().status()).isEqualTo(AssessmentResult.DRAFT);
        assertThat(result.getValue().overallBand()).isNull();
    }

    @Test
    void writingItemsAreNotGradedHereAndEveryObjectiveItemGetsAResult() {
        answer(listening, "A");
        answer(reading, "B");
        items.add(item(writing, "{\"answerSpec\":{\"type\":\"ESSAY\",\"passBand\":6.0},\"maxScore\":1}"));

        service.gradeListeningAndReading(attempt());

        ArgumentCaptor<List<ItemResult>> graded = ArgumentCaptor.forClass(List.class);
        verify(itemResults).saveAll(graded.capture());
        assertThat(graded.getValue()).hasSize(2);
        assertThat(graded.getValue()).extracting(ItemResult::correct).containsExactly(true, false);
    }

    @Test
    void anOmittedAnswerScoresZero() {
        items.add(item(listening, CHOICE));

        service.gradeListeningAndReading(attempt());

        ArgumentCaptor<List<ItemResult>> graded = ArgumentCaptor.forClass(List.class);
        verify(itemResults).saveAll(graded.capture());
        assertThat(graded.getValue().getFirst().score()).isZero();
        assertThat(graded.getValue().getFirst().maxScore()).isEqualTo(1.0);
    }

    @Test
    void anAttemptThatAlreadyHasAResultIsLeftAlone() {
        answer(listening, "A");
        when(results.findLatestByAttemptId(attemptId)).thenReturn(Optional.of(
                new AssessmentResult(UUID.randomUUID(), attemptId, 1, AssessmentResult.DRAFT, null, null)));

        service.gradeListeningAndReading(attempt());

        verify(results, never()).save(any());
        verify(skillScores, never()).saveAll(any());
    }

    private void answer(UUID section, String value) {
        AttemptItem item = item(section, CHOICE);
        items.add(item);
        answers.add(new AttemptResponse(UUID.randomUUID(), item.id(), "{\"answer\":\"" + value + "\"}", 1, 1,
                Instant.now(), null));
    }

    private AttemptItem item(UUID section, String answerSnapshot) {
        return new AttemptItem(UUID.randomUUID(), section, UUID.randomUUID(), items.size() + 1, "{}", answerSnapshot, "[]");
    }

    private AttemptSection section(UUID id, String skill, int order) {
        return new AttemptSection(id, attemptId, UUID.randomUUID(), order, "{\"skill\":\"" + skill + "\"}", null, null, null);
    }

    private AssessmentAttempt attempt() {
        Instant now = Instant.now();
        return new AssessmentAttempt(attemptId, UUID.randomUUID(), UUID.randomUUID(), AttemptType.MOCK, AttemptMode.TIMED,
                AttemptChannel.WEB, AttemptStatus.SUBMITTED, now, now, null, 0, now, now, null, UUID.randomUUID(),
                AttemptScope.FULL, null, null);
    }
}