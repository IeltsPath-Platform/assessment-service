package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.command.CompleteHumanReviewCommand;
import com.ieltspath.assessment.application.command.CompleteHumanReviewCommand.Criterion;
import com.ieltspath.assessment.application.port.ErrorTypeCatalog;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class HumanReviewCriteriaValidationTest {
    private final UUID job = UUID.randomUUID();
    private final UUID examiner = UUID.randomUUID();
    private final HumanReviewStore store = mock(HumanReviewStore.class);
    private final ErrorTypeCatalog catalog = mock(ErrorTypeCatalog.class);
    private final GradingCompletedAnnouncer completed = mock(GradingCompletedAnnouncer.class);
    private final HumanReviewCompletedAnnouncer learning = mock(HumanReviewCompletedAnnouncer.class);
    private final HumanReviewService service = new HumanReviewService(store, new ObjectMapper(), catalog,
            mock(ExaminerAssignmentService.class), mock(GradingRequestAnnouncer.class), completed, learning,
            mock(MockExaminerResultService.class), mock(TestExaminerResultService.class));

    static Stream<List<Criterion>> invalidWritingCriteria() {
        return Stream.of(
                criteria("madeUp", "coherence", "lexical", "grammar"),
                criteria("taskResponse", "coherence", "lexical", "lexical"),
                criteria("TR", "CC", "LR", "GRA"),
                criteria("FC", "LR", "GRA", "PR"),
                criteria("taskResponse", "coherence", "grammar"),
                criteria("taskResponse", "coherence", "lexical", "grammar", "extra"),
                criteria("", "coherence", "lexical", "grammar"),
                criteria(null, "coherence", "lexical", "grammar"),
                Arrays.asList(null, criterion("coherence"), criterion("lexical"), criterion("grammar")),
                List.of());
    }

    @ParameterizedTest
    @MethodSource("invalidWritingCriteria")
    void invalidWritingCriteriaAreRejectedBeforeSavingOrAnnouncing(List<Criterion> criteria) {
        when(store.skillOf(job)).thenReturn(Optional.of("WRITING"));

        assertThatThrownBy(() -> service.complete(job, examiner, command(criteria)))
                .isInstanceOf(InvalidAssessmentStateException.class);

        verify(store, never()).complete(any(), any(), any(), any(), any(), any(), any(), any(), any());
        verifyNoInteractions(catalog, completed, learning);
    }

    @Test
    void allWritingCriteriaArePreservedForLearning() {
        var criteria = criteria("taskResponse", "coherence", "lexical", "grammar");
        when(store.skillOf(job)).thenReturn(Optional.of("WRITING"));
        UUID learner = UUID.randomUUID(), review = UUID.randomUUID(), source = UUID.randomUUID();
        when(store.complete(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(new HumanReviewStore.Completed(learner, review, source, "WRITING")));

        service.complete(job, examiner, command(criteria));

        verify(learning).announce(eq(learner), eq(review), eq(source),
                eq(HumanReviewService.criterionBands(criteria)), eq(List.of()), isNull(), any());
    }

    @Test
    void speakingRetainsItsOwnFourCriteria() {
        when(store.skillOf(job)).thenReturn(Optional.of("SPEAKING"));
        service.complete(job, examiner, command(criteria("FC", "LR", "GRA", "PR")));
        verify(store).complete(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    private static CompleteHumanReviewCommand command(List<Criterion> criteria) {
        return new CompleteHumanReviewCommand(new BigDecimal("6.0"), criteria, List.of(), List.of(), "Nhận xét bài làm.");
    }

    private static List<Criterion> criteria(String... names) {
        return Arrays.stream(names).map(HumanReviewCriteriaValidationTest::criterion).toList();
    }

    private static Criterion criterion(String name) {
        return new Criterion(name, new BigDecimal("6.0"), "Nhận xét tiêu chí.");
    }
}
