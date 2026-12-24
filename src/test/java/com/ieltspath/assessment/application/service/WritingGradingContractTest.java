package com.ieltspath.assessment.application.service;

import com.ieltspath.events.assessment.EssayGradingCompletedV1;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import com.ieltspath.events.grading.WritingGradeV1;
import com.ieltspath.events.grading.WritingGradingCompletedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class WritingGradingContractTest {
    private final UUID attempt = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID item = UUID.randomUUID();

    @Test
    void anEssayIsSentWithItsPromptUnderTheNamesTheAnswerComesBackWith() {
        UUID question = UUID.randomUUID();
        UUID point = UUID.randomUUID();
        var essay = new EssayGradingRequestedV1.Item(item, question, "The chart shows...", "TASK_1", 150,
                new BigDecimal("6.0"), "1990: 5%", List.of(point), "The chart gives information.");

        var data = WritingGradingContract.toRequest(attempt, user, essay, true, Instant.now()).data();

        assertThat(data).isEqualTo(new WritingGradingRequestedV1.Data("assessment", item, attempt, user, true,
                new WritingGradingRequestedV1.Prompt(question, "The chart shows...", "TASK_1", 150, null,
                        new BigDecimal("6.0"), "1990: 5%", List.of(point), null, List.of()),
                "The chart gives information."));
    }

    @Test
    void aGradeBecomesTheBandAndAShortCommentPerCriterion() {
        var criterion = new WritingGradeV1.Criterion("TR", new BigDecimal("6.0"), List.of("Clear position."),
                List.of("Develop the second idea."), null, null, null, null, null);
        var grade = new WritingGradeV1(List.of(criterion), List.of(), "A fair essay.", new BigDecimal("6.5"), null, null,
                null, null, List.of(new WritingGradeV1.Priority("Develop ideas", null, null, null, null)), null, null,
                null, null, null, null);

        var result = WritingGradingContract.toResult(answer(WritingGradingCompletedV1.GRADED, null, "WT2@1", grade));

        assertThat(result).isEqualTo(new EssayGradingCompletedV1.Data(attempt, user, List.of(
                new EssayGradingCompletedV1.Item(item, "GRADED", new BigDecimal("6.5"), "A fair essay.",
                        List.of(new EssayGradingCompletedV1.Criterion("TR", new BigDecimal("6.0"),
                                "Clear position. Develop the second idea.")), List.of("Develop ideas"), "WT2@1", null))));
    }

    @Test
    void anEssayWithoutAGradeKeepsItsReason() {
        var failed = WritingGradingContract.toResult(answer(WritingGradingCompletedV1.FAILED, "DAILY_LIMIT_REACHED",
                null, null)).items().getFirst();
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.failureCode()).isEqualTo("DAILY_LIMIT_REACHED");

        var bandless = new WritingGradeV1(List.of(), List.of(), null, null, null, null, null, null, null, null, null,
                null, null, null, null);
        var unusable = WritingGradingContract.toResult(answer(WritingGradingCompletedV1.GRADED, null, "WT2@1", bandless))
                .items().getFirst();
        assertThat(unusable.status()).isEqualTo("FAILED");
        assertThat(unusable.failureCode()).isEqualTo("GRADING_FAILED");
    }

    @Test
    void anEssayAtTheLengthLimitIsAcceptedAndALongerOneIsNot() {
        int limit = WritingGradingRequestedV1.MAX_ESSAY_CHARS;
        assertThat(WritingGradingContract.accepts(essay("TASK_2", "a".repeat(limit)))).isTrue();
        assertThat(WritingGradingContract.accepts(essay("TASK_2", "a".repeat(limit + 1)))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SHORT", "TASK_3"})
    void aTaskThatIsNotATestEssayIsNotSent(String task) {
        assertThat(WritingGradingContract.accepts(essay(task, "An essay."))).isFalse();
    }

    private EssayGradingRequestedV1.Item essay(String task, String text) {
        return new EssayGradingRequestedV1.Item(item, UUID.randomUUID(), "Discuss.", task, 250, null, null, List.of(),
                text);
    }

    private WritingGradingCompletedV1.Data answer(String status, String failureCode, String promptVersion,
                                                  WritingGradeV1 grade) {
        return new WritingGradingCompletedV1.Data(UUID.randomUUID(), "assessment", item, attempt, user, status,
                failureCode, promptVersion, grade);
    }
}
