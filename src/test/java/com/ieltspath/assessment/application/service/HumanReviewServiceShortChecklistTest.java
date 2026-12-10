package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.command.CompleteHumanReviewCommand;
import com.ieltspath.assessment.application.command.CompleteHumanReviewCommand.ChecklistJudgment;
import com.ieltspath.assessment.application.exception.ChecklistIncompleteException;
import com.ieltspath.assessment.application.port.ErrorTypeCatalog;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.events.assessment.HumanReviewCompletedV1;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The examiner's checklist of a short writing review: every item once, no band, announced with its judgments. */
class HumanReviewServiceShortChecklistTest {
    private static final UUID JOB = UUID.randomUUID();
    private static final UUID EXAMINER = UUID.randomUUID();
    private static final UUID LEARNER = UUID.randomUUID();
    private static final UUID REVIEW = UUID.randomUUID();
    private static final UUID SOURCE = UUID.randomUUID();

    private final HumanReviewStore store = mock(HumanReviewStore.class);
    private final GradingCompletedAnnouncer completed = mock(GradingCompletedAnnouncer.class);
    private final HumanReviewCompletedAnnouncer learning = mock(HumanReviewCompletedAnnouncer.class);
    private final ObjectMapper json = new ObjectMapper();
    private HumanReviewService service;

    @BeforeEach
    void setUp() {
        service = new HumanReviewService(store, json, mock(ErrorTypeCatalog.class), mock(ExaminerAssignmentService.class),
                mock(GradingRequestAnnouncer.class), completed, learning,
                mock(MockExaminerResultService.class), mock(TestExaminerResultService.class));
        when(store.skillOf(JOB)).thenReturn(Optional.of("WRITING"));
        when(store.checklistCodesOf(JOB)).thenReturn(Optional.of(List.of("OV_TREND", "DATA_FIG")));
        when(store.complete(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(
                Optional.of(new HumanReviewStore.Completed(LEARNER, REVIEW, SOURCE, "WRITING")));
    }

    private static CompleteHumanReviewCommand checklistOnly(ChecklistJudgment... items) {
        return new CompleteHumanReviewCommand(null, null, List.of(), List.of(), null, null, List.of(items));
    }

    @Test
    void everyItemJudgedOnceIsStoredInTheChecklistOrderAndAnnouncedWithoutBands() {
        service.complete(JOB, EXAMINER, checklistOnly(new ChecklistJudgment("DATA_FIG", "FAIL"),
                new ChecklistJudgment("OV_TREND", "PASS")));

        ArgumentCaptor<JsonNode> stored = ArgumentCaptor.forClass(JsonNode.class);
        verify(store).complete(eq(JOB), eq(EXAMINER), eq((BigDecimal) null), eq((JsonNode) null), eq(List.of()), eq((String) null),
                eq((JsonNode) null), eq((JsonNode) null), stored.capture());
        assertEquals("[{\"code\":\"OV_TREND\",\"judgment\":\"PASS\"},{\"code\":\"DATA_FIG\",\"judgment\":\"FAIL\"}]",
                stored.getValue().toString());
        verify(learning).announce(eq(LEARNER), eq(REVIEW), eq(SOURCE), eq(List.of()), eq(List.of()),
                eq(List.of(new HumanReviewCompletedV1.ChecklistItem("OV_TREND", "PASS"),
                        new HumanReviewCompletedV1.ChecklistItem("DATA_FIG", "FAIL"))), any(Instant.class));
    }

    @Test
    void aMissingRepeatedOrUnknownItemIsRefusedWithTheExpectedCodesAndNothingIsStored() {
        List<CompleteHumanReviewCommand> wrong = List.of(
                checklistOnly(new ChecklistJudgment("OV_TREND", "PASS")),
                checklistOnly(new ChecklistJudgment("OV_TREND", "PASS"), new ChecklistJudgment("OV_TREND", "FAIL")),
                checklistOnly(new ChecklistJudgment("OV_TREND", "PASS"), new ChecklistJudgment("MADE_UP", "PASS")),
                checklistOnly(new ChecklistJudgment("OV_TREND", "PASS"), new ChecklistJudgment("DATA_FIG", "PASS"),
                        new ChecklistJudgment("MADE_UP", "PASS")),
                new CompleteHumanReviewCommand(null, null, List.of(), List.of(), null, null, null));

        for (CompleteHumanReviewCommand command : wrong) {
            ChecklistIncompleteException refused = assertThrows(ChecklistIncompleteException.class,
                    () -> service.complete(JOB, EXAMINER, command));
            assertEquals(List.of("OV_TREND", "DATA_FIG"), refused.getExpectedCodes());
        }

        verify(store, never()).complete(any(), any(), any(), any(), anyList(), any(), any(), any(), any());
        verify(learning, never()).announce(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aJudgmentThatIsNotPassOrFailIsRefused() {
        assertThrows(InvalidAssessmentStateException.class, () -> service.complete(JOB, EXAMINER,
                checklistOnly(new ChecklistJudgment("OV_TREND", "MAYBE"), new ChecklistJudgment("DATA_FIG", "PASS"))));

        verify(store, never()).complete(any(), any(), any(), any(), anyList(), any(), any(), any(), any());
    }

    @Test
    void aShortReviewTakesNoBandAndNoCriteria() {
        List<ChecklistJudgment> all = List.of(new ChecklistJudgment("OV_TREND", "PASS"), new ChecklistJudgment("DATA_FIG", "PASS"));
        assertThrows(InvalidAssessmentStateException.class, () -> service.complete(JOB, EXAMINER,
                new CompleteHumanReviewCommand(new BigDecimal("6.5"), null, List.of(), List.of(), null, null, all)));
        assertThrows(InvalidAssessmentStateException.class, () -> service.complete(JOB, EXAMINER,
                new CompleteHumanReviewCommand(null, List.of(new CompleteHumanReviewCommand.Criterion("GRA", new BigDecimal("6.0"), "c")),
                        List.of(), List.of(), null, null, all)));

        verify(store, never()).complete(any(), any(), any(), any(), anyList(), any(), any(), any(), any());
    }

    @Test
    void aBandedReviewTakesNoChecklistAndStillNeedsItsBands() {
        when(store.checklistCodesOf(JOB)).thenReturn(Optional.empty());
        List<CompleteHumanReviewCommand.Criterion> criteria = List.of("taskResponse", "coherence", "lexical", "grammar")
                .stream().map(code -> new CompleteHumanReviewCommand.Criterion(code, new BigDecimal("6.0"), "c")).toList();

        assertThrows(InvalidAssessmentStateException.class, () -> service.complete(JOB, EXAMINER,
                new CompleteHumanReviewCommand(new BigDecimal("6.0"), criteria, List.of(), List.of(), "f", null,
                        List.of(new ChecklistJudgment("OV_TREND", "PASS")))));
        assertThrows(InvalidAssessmentStateException.class, () -> service.complete(JOB, EXAMINER,
                new CompleteHumanReviewCommand(null, criteria, List.of(), List.of(), "f")));

        verify(store, never()).complete(any(), any(), any(), any(), anyList(), any(), any(), any(), any());
    }

    @Test
    void aBandedReviewIsStoredAsBeforeAndAnnouncedWithoutAChecklist() {
        when(store.checklistCodesOf(JOB)).thenReturn(Optional.empty());
        List<CompleteHumanReviewCommand.Criterion> criteria = List.of("taskResponse", "coherence", "lexical", "grammar")
                .stream().map(code -> new CompleteHumanReviewCommand.Criterion(code, new BigDecimal("6.0"), "c")).toList();

        service.complete(JOB, EXAMINER, new CompleteHumanReviewCommand(new BigDecimal("6.0"), criteria, List.of(), List.of(), "f"));

        ArgumentCaptor<JsonNode> storedChecklist = ArgumentCaptor.forClass(JsonNode.class);
        verify(store).complete(eq(JOB), eq(EXAMINER), eq(new BigDecimal("6.0")), any(JsonNode.class), eq(List.of()), eq("f"),
                eq((JsonNode) null), eq((JsonNode) null), storedChecklist.capture());
        assertNull(storedChecklist.getValue());
        verify(learning).announce(eq(LEARNER), eq(REVIEW), eq(SOURCE),
                eq(HumanReviewService.criterionBands(criteria)), eq(List.of()),
                eq((List<HumanReviewCompletedV1.ChecklistItem>) null), any(Instant.class));
    }
}
