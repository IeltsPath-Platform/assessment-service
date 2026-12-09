package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.api.dto.response.PlacementResultResponse;
import com.ieltspath.assessment.application.port.*;
import com.ieltspath.assessment.application.result.PlacementResult;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AssessmentResult;
import com.ieltspath.assessment.domain.repository.*;
import com.ieltspath.assessment.domain.vo.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ResultGradingSourceTest {
    @ParameterizedTest
    @EnumSource(value = AttemptType.class, names = {"PLACEMENT", "MOCK"})
    void responseIdentifiesStoredAndExaminerSpeakingResults(AttemptType type) {
        var json = new ObjectMapper().findAndRegisterModules();
        UUID id = UUID.randomUUID(), user = UUID.randomUUID(), resultId = UUID.randomUUID();
        var attempts = mock(AssessmentAttemptRepository.class);
        var results = mock(AssessmentResultRepository.class);
        var grading = mock(PlacementGradingService.class);
        var scores = mock(SkillScoreRepository.class);
        var speaking = mock(PlacementSpeakingGradeStore.class);
        var system = mock(TestExaminerReviewStore.class);
        var paid = mock(MockExaminerStore.class);
        var report = new PlacementReportAssembler(mock(AttemptSectionRepository.class), mock(AttemptItemRepository.class),
                mock(AttemptResponseRepository.class), mock(ItemResultRepository.class), mock(GateEssayJobStore.class), json);
        report.setExaminerReviews(system, paid);
        var attempt = mock(AssessmentAttempt.class);
        when(attempt.getId()).thenReturn(id);
        when(attempt.getAttemptType()).thenReturn(type);
        when(attempts.findByIdAndUserId(id, user)).thenReturn(Optional.of(attempt));
        when(results.findLatestCompletedByAttemptId(id)).thenReturn(Optional.of(new AssessmentResult(
                resultId, id, 1, AssessmentResult.COMPLETED, 6.0, Instant.now())));
        when(grading.skillBands(id, resultId)).thenReturn(new EnumMap<>(Skill.class));
        java.util.function.Supplier<PlacementResult> read = () -> type == AttemptType.MOCK
                ? new GetMockResultUseCase(attempts, results, scores, report, speaking, json).execute(user, id)
                : new GetPlacementResultUseCase(attempts, results, grading, report, speaking, json).execute(user, id);
        when(speaking.find(id)).thenReturn(Optional.of(new PlacementSpeakingGradeStore.Grade(
                "GRADED", 6.0, "{\"summary\":\"Stored comments\",\"criteria\":[]}", null, null, null)));
        assertThat(json.valueToTree(PlacementResultResponse.from(read.get())).path("speakingFeedback")
                .path("gradedBy").asText()).isEqualTo("AI");
        when(speaking.find(id)).thenReturn(Optional.of(new PlacementSpeakingGradeStore.Grade(
                "GRADED", null, "{\"summary\":\"No score\"}", null, null, null)));
        assertThat(json.valueToTree(PlacementResultResponse.from(read.get())).path("speakingFeedback")
                .path("gradedBy").isNull()).isTrue();
        when(system.forAttempt(id)).thenReturn(List.of(new TestExaminerReviewStore.Review(UUID.randomUUID(), id,
                null, UUID.randomUUID(), user, "DONE", new BigDecimal("7"), json.createArrayNode(), List.of(),
                "Teacher comments", UUID.randomUUID(), "SPEAKING")));
        var response = json.valueToTree(PlacementResultResponse.from(read.get())).path("speakingFeedback");
        assertThat(response.path("gradedBy").asText()).isEqualTo("EXAMINER");
        assertThat(response.path("summary").asText()).isEqualTo("Teacher comments");
        when(system.forAttempt(id)).thenReturn(List.of());
        when(paid.reviews(id)).thenReturn(List.of(new MockExaminerStore.Review(UUID.randomUUID(), UUID.randomUUID(),
                null, "SPEAKING", null, UUID.randomUUID(), "COMPLETED", UUID.randomUUID(), new BigDecimal("7"),
                "Paid teacher comments", Instant.now(), 0)));
        assertThat(json.valueToTree(PlacementResultResponse.from(read.get())).path("speakingFeedback")
                .path("gradedBy").asText()).isEqualTo("EXAMINER");
    }
}
