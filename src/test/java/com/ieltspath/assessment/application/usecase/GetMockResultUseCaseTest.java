package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AssessmentResult;
import com.ieltspath.assessment.domain.entity.SkillScore;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AssessmentResultRepository;
import com.ieltspath.assessment.domain.repository.SkillScoreRepository;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.GradingSource;
import com.ieltspath.assessment.domain.vo.Skill;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GetMockResultUseCaseTest {
    private final AssessmentAttemptRepository attempts = mock(AssessmentAttemptRepository.class);
    private final AssessmentResultRepository results = mock(AssessmentResultRepository.class);
    private final SkillScoreRepository skillScores = mock(SkillScoreRepository.class);
    private final PlacementReportAssembler report = mock(PlacementReportAssembler.class);
    private final PlacementSpeakingGradeStore speakingGrades = mock(PlacementSpeakingGradeStore.class);
    private final GetMockResultUseCase useCase = new GetMockResultUseCase(attempts, results, skillScores, report,
            speakingGrades, new ObjectMapper());
    private final UUID user = UUID.randomUUID();
    private final UUID attemptId = UUID.randomUUID();

    @Test
    void anAttemptThatIsNotAMockExamIsNotFound() {
        var attempt = mock(AssessmentAttempt.class);
        when(attempt.getAttemptType()).thenReturn(AttemptType.PLACEMENT);
        when(attempts.findByIdAndUserId(attemptId, user)).thenReturn(Optional.of(attempt));

        assertThrows(AssessmentNotFoundException.class, () -> useCase.execute(user, attemptId));
    }

    @Test
    void aSkillWithoutABandIsLeftOutAndThePartialFlagIsKept() {
        var attempt = mock(AssessmentAttempt.class);
        when(attempt.getAttemptType()).thenReturn(AttemptType.MOCK);
        when(attempt.getId()).thenReturn(attemptId);
        when(attempts.findByIdAndUserId(attemptId, user)).thenReturn(Optional.of(attempt));
        UUID resultId = UUID.randomUUID();
        var result = new AssessmentResult(resultId, attemptId, 1, AssessmentResult.COMPLETED, null, Instant.now(),
                null, null, true);
        when(results.findLatestCompletedByAttemptId(attemptId)).thenReturn(Optional.of(result));
        when(skillScores.findByResultId(resultId)).thenReturn(List.of(
                new SkillScore(UUID.randomUUID(), resultId, Skill.READING, null, 6.5, GradingSource.AUTO, null),
                new SkillScore(UUID.randomUUID(), resultId, Skill.SPEAKING, null, null, GradingSource.AUTO, null),
                new SkillScore(UUID.randomUUID(), resultId, Skill.LISTENING, null, 7.0, GradingSource.AUTO, null)));
        when(report.sections(any(), any())).thenReturn(List.of());
        when(speakingGrades.find(attemptId)).thenReturn(Optional.empty());

        var read = useCase.execute(user, attemptId);

        assertTrue(read.partial());
        assertEquals(List.of(Skill.LISTENING, Skill.READING), read.skills().stream().map(band -> band.skill()).toList());
    }
}
