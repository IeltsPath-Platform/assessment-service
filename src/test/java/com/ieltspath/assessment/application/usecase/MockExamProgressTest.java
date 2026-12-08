package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.domain.vo.AttemptScope;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MockExamProgressTest {
    private static final Instant START = Instant.parse("2026-12-07T08:00:00Z");
    private static final long LISTENING = 1800;
    private static final long READING = 3600;
    private static final long WRITING = 3600;
    private static final long SPEAKING = 840;

    private final List<AttemptSection> stored = new ArrayList<>();
    private final MockExamGradingService grading = mock(MockExamGradingService.class);
    private final MockExamAiGrading aiGrading = mock(MockExamAiGrading.class);
    private AttemptSectionRepository sections;
    private AssessmentAttemptRepository attempts;
    private MockExamProgress progress;
    private AssessmentAttempt attempt;
    private UUID attemptId;

    @BeforeEach
    void setUp() {
        attemptId = UUID.randomUUID();
        attempt = attempt(AttemptType.MOCK);
        sections = mock(AttemptSectionRepository.class);
        when(sections.findByAttemptId(attemptId)).thenAnswer(call -> List.copyOf(stored));
        when(sections.saveAll(any())).thenAnswer(call -> {
            List<AttemptSection> changed = call.getArgument(0);
            for (AttemptSection section : changed) {
                stored.replaceAll(existing -> existing.id().equals(section.id()) ? section : existing);
            }
            return changed;
        });
        attempts = mock(AssessmentAttemptRepository.class);
        when(attempts.save(any())).thenAnswer(call -> call.getArgument(0));
        when(attempts.findById(attemptId)).thenAnswer(call -> Optional.of(attempt));
        progress = new MockExamProgress(attempts, sections, grading, aiGrading, new ObjectMapper(), 10);
        stored.add(section("LISTENING", LISTENING, 1));
        stored.add(section("LISTENING", null, 2));
        stored.add(section("READING", READING, 3));
        stored.add(section("WRITING", WRITING, 4));
        stored.add(section("SPEAKING", SPEAKING, 5));
    }

    @Test
    void theFirstSkillOpensWhenTheExamBegins() {
        progress.begin(attempt);

        assertThat(startedAt(1)).isEqualTo(START);
        assertThat(startedAt(2)).isEqualTo(START);
        assertThat(startedAt(3)).isNull();
        assertThat(attempt.getStatus()).isEqualTo(AttemptStatus.IN_PROGRESS);
    }

    @Test
    void handingInTheWholeExamGradesTheObjectiveSkillsThenSendsTheRestToTheAi() {
        progress.begin(attempt);

        assertThat(progress.finishAll(attempt, START.plusSeconds(5))).isTrue();

        var order = org.mockito.Mockito.inOrder(grading, aiGrading);
        order.verify(grading).gradeListeningAndReading(attempt);
        order.verify(aiGrading).onSubmit(attempt);
    }

    @Test
    void nothingChangesBeforeTheDeadline() {
        progress.begin(attempt);

        assertThat(progress.advance(attempt, START.plusSeconds(LISTENING - 1))).isFalse();

        assertThat(completedAt(1)).isNull();
        assertThat(startedAt(3)).isNull();
    }

    @Test
    void aRequestJustAfterTheDeadlineStillCountsInsideTheGrace() {
        progress.begin(attempt);

        progress.advance(attempt, START.plusSeconds(LISTENING + 5));

        assertThat(completedAt(1)).isNull();
    }

    @Test
    void aSkillThatRanOutIsLockedAtItsDeadlineAndTheNextOneOpensThere() {
        progress.begin(attempt);
        Instant deadline = START.plusSeconds(LISTENING);

        assertThat(progress.advance(attempt, deadline.plusSeconds(11))).isFalse();

        assertThat(completedAt(1)).isEqualTo(deadline);
        assertThat(completedAt(2)).isEqualTo(deadline);
        assertThat(startedAt(3)).isEqualTo(deadline);
        assertThat(completedAt(3)).isNull();
        assertThat(startedAt(4)).isNull();
    }

    @Test
    void anAbandonedExamIsLockedSkillBySkillAndThenSubmittedAtTheLastDeadline() {
        progress.begin(attempt);
        Instant end = START.plusSeconds(LISTENING + READING + WRITING + SPEAKING);

        assertThat(progress.advance(attempt, end.plusSeconds(3600))).isTrue();

        assertThat(completedAt(3)).isEqualTo(START.plusSeconds(LISTENING + READING));
        assertThat(startedAt(5)).isEqualTo(START.plusSeconds(LISTENING + READING + WRITING));
        assertThat(completedAt(5)).isEqualTo(end);
        assertThat(attempt.getStatus()).isEqualTo(AttemptStatus.SUBMITTED);
        assertThat(attempt.getSubmittedAt()).isEqualTo(end);
        verify(grading).gradeListeningAndReading(attempt);
    }

    @Test
    void handingInASkillEarlyOpensTheNextOneAtThatMoment() {
        progress.begin(attempt);
        Instant now = START.plusSeconds(600);

        assertThat(progress.finishCurrentSkill(attempt, now)).isFalse();

        assertThat(completedAt(1)).isEqualTo(now);
        assertThat(completedAt(2)).isEqualTo(now);
        assertThat(startedAt(3)).isEqualTo(now);
        assertThat(completedAt(3)).isNull();
    }

    @Test
    void theNextSkillClockStartsWhenTheLearnerHandedInSoItsDeadlineMovesEarlier() {
        progress.begin(attempt);
        Instant handedIn = START.plusSeconds(600);
        progress.finishCurrentSkill(attempt, handedIn);

        assertThat(progress.deadlines(stored).get(stored.get(2).id())).isEqualTo(handedIn.plusSeconds(READING));
        progress.advance(attempt, handedIn.plusSeconds(READING + 11));
        assertThat(completedAt(3)).isEqualTo(handedIn.plusSeconds(READING));
    }

    @Test
    void handingInTheWholeExamEndsEverySkillNowAndGradesIt() {
        progress.begin(attempt);
        Instant now = START.plusSeconds(900);

        assertThat(progress.finishAll(attempt, now)).isTrue();

        assertThat(stored).allSatisfy(section -> assertThat(section.completedAt()).isEqualTo(now));
        assertThat(startedAt(5)).isEqualTo(now);
        assertThat(attempt.getStatus()).isEqualTo(AttemptStatus.SUBMITTED);
        assertThat(attempt.getSubmittedAt()).isEqualTo(now);
        verify(grading).gradeListeningAndReading(attempt);
    }

    @Test
    void deadlinesAreKnownOnlyForSkillsThatHaveOpened() {
        progress.begin(attempt);

        var deadlines = progress.deadlines(stored);

        assertThat(deadlines.get(stored.get(0).id())).isEqualTo(START.plusSeconds(LISTENING));
        assertThat(deadlines.get(stored.get(1).id())).isEqualTo(START.plusSeconds(LISTENING));
        assertThat(deadlines).doesNotContainKey(stored.get(2).id());
    }

    @Test
    void anAttemptThatIsNotAMockExamOrIsOverIsLeftAlone() {
        AssessmentAttempt practice = attempt(AttemptType.OFFICIAL_PRACTICE);
        assertThat(progress.advance(practice, START.plusSeconds(99_999))).isFalse();
        assertThat(progress.finishAll(practice, START.plusSeconds(99_999))).isFalse();

        progress.begin(attempt);
        progress.finishAll(attempt, START.plusSeconds(10));
        assertThat(progress.advance(attempt, START.plusSeconds(99_999))).isFalse();
        verify(grading).gradeListeningAndReading(any());
        verify(sections, never()).findByAttemptId(practice.getId());
    }

    private AssessmentAttempt attempt(AttemptType type) {
        UUID id = type == AttemptType.MOCK ? attemptId : UUID.randomUUID();
        return new AssessmentAttempt(id, UUID.randomUUID(), UUID.randomUUID(), type, AttemptMode.TIMED, AttemptChannel.WEB,
                AttemptStatus.IN_PROGRESS, START, null, null, 0, START, START, null, UUID.randomUUID(),
                AttemptScope.FULL, null, null);
    }

    private AttemptSection section(String skill, Long limit, int order) {
        String snapshot = "{\"skill\":\"" + skill + "\"" + (limit == null ? "" : ",\"timeLimitSeconds\":" + limit) + "}";
        return new AttemptSection(UUID.randomUUID(), attemptId, UUID.randomUUID(), order, snapshot);
    }

    private Instant startedAt(int order) {
        return stored.get(order - 1).startedAt();
    }

    private Instant completedAt(int order) {
        return stored.get(order - 1).completedAt();
    }
}
