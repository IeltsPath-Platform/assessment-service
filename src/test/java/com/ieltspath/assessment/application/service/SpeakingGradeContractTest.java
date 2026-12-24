package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore.RecordingItem;
import com.ieltspath.events.assessment.SpeakingGradingCompletedV1;
import com.ieltspath.events.grading.SpeakingGradeCompletedV1;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SpeakingGradeContractTest {
    private final UUID attempt = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();

    @Test
    void theAnswersAreSentInTheOrderOfTheTestAndAlwaysNeedAnOverallBand() {
        var data = SpeakingGradeContract.toRequest(attempt, user, List.of(recording(2, 1, "Describe a trip."),
                recording(1, 2, "Do you work?"), recording(1, 1, "Where do you live?")), Instant.now()).data();

        assertThat(data).isEqualTo(new SpeakingGradeRequestedV1.Data("assessment", attempt, attempt, user, "PART", true,
                List.of(sent(1, 1, "Where do you live?"), sent(1, 2, "Do you work?"), sent(2, 1, "Describe a trip.")),
                null, List.of()));
    }

    @Test
    void twoSectionsOfTheSamePartGoOnCounting() {
        var recordings = SpeakingGradeContract.toRequest(attempt, user, List.of(recording(1, 1, "Home?"),
                recording(1, 2, "Town?"), recording(1, 1, "Food?"), recording(1, 2, "Cooking?")), Instant.now()).data()
                .recordings();

        assertThat(recordings).extracting(SpeakingGradeRequestedV1.Recording::questionNo).containsExactly(1, 2, 3, 4);
        assertThat(recordings).extracting(SpeakingGradeRequestedV1.Recording::question)
                .containsExactlyInAnyOrder("Home?", "Town?", "Food?", "Cooking?");
    }

    @Test
    void aGradeBecomesTheBandAndACommentPerCriterion() {
        var answer = answer("GRADED", null, new SpeakingGradeCompletedV1.Grade(new BigDecimal("6.5"),
                List.of(new SpeakingGradeCompletedV1.Criterion("FC", new BigDecimal("6.0"), "Speaks at length.")),
                "A fair answer.", "IELTS_SPEAKING", 3, "s3", "a".repeat(64), Map.of(), Map.of()));

        var result = SpeakingGradeContract.toResult(answer);

        assertThat(result.eventId()).isEqualTo(answer.eventId());
        assertThat(result.data()).isEqualTo(new SpeakingGradingCompletedV1.Data(attempt, user, "GRADED",
                new BigDecimal("6.5"), List.of(new SpeakingGradingCompletedV1.Criterion("FC", new BigDecimal("6.0"),
                "Speaks at length.")), "A fair answer.", "IELTS_SPEAKING", 3, null));
    }

    @Test
    void aGradeWithoutABandCountsAsNoGrade() {
        var result = SpeakingGradeContract.toResult(answer("GRADED", null, new SpeakingGradeCompletedV1.Grade(null,
                List.of(), "ok", "IELTS_SPEAKING", 3, "s3", "a".repeat(64), Map.of(), Map.of()))).data();

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.failureCode()).isEqualTo("GRADING_FAILED");
    }

    @ParameterizedTest
    @CsvSource({"NO_SPEECH,NO_SPEECH", "RECORDING_UNAVAILABLE,RECORDING_UNAVAILABLE", "LLM_FAILED,LLM_FAILED",
            "SOMETHING_NEW,GRADING_FAILED", ",GRADING_FAILED"})
    void aFailureKeepsACodeTheExaminerRulesKnow(String code, String expected) {
        String kept = SpeakingGradeContract.toResult(answer("FAILED", code, null)).data().failureCode();

        assertThat(kept).isEqualTo(expected);
        assertThat(SystemExaminerReviews.recoverablePlacementSpeaking(kept))
                .isEqualTo(!kept.equals("NO_SPEECH") && !kept.equals("RECORDING_UNAVAILABLE"));
    }

    private RecordingItem recording(int part, int question, String text) {
        return new RecordingItem(UUID.randomUUID(), part, question, text, key(text));
    }

    private SpeakingGradeRequestedV1.Recording sent(int part, int question, String text) {
        return new SpeakingGradeRequestedV1.Recording(part, question, text, key(text));
    }

    private String key(String text) {
        return "speaking/" + user + "/" + text.hashCode() + ".wav";
    }

    private SpeakingGradeCompletedV1 answer(String status, String code, SpeakingGradeCompletedV1.Grade grade) {
        return new SpeakingGradeCompletedV1(UUID.randomUUID(), SpeakingGradeCompletedV1.EVENT_TYPE, Instant.now(),
                SpeakingGradeCompletedV1.SOURCE, new SpeakingGradeCompletedV1.Data(UUID.randomUUID(), "assessment",
                attempt, attempt, user, status, code, grade));
    }
}
