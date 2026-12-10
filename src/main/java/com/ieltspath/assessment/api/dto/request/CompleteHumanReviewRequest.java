package com.ieltspath.assessment.api.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ieltspath.assessment.application.command.CompleteHumanReviewCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/**
 * An examiner's finished review. A banded review (Task 1, Task 2, Speaking) carries {@code band}, {@code criteria} and
 * {@code feedback}. A short writing review carries the {@code checklist} judgments instead and leaves the band and the
 * criteria out; {@code feedback} is then optional.
 */
public record CompleteHumanReviewRequest(
        @DecimalMin("0.0") @DecimalMax("9.0") BigDecimal band,
        List<@Valid @NotNull Criterion> criteria,
        @NotNull List<@NotBlank String> errorCodes,
        String feedback,
        @Size(max = 200) List<@Valid @NotNull Annotation> annotations,
        /** Speaking only: notes pinned to a moment, per-question comments and a structured summary. */
        @Valid SpeakingReviewDetailRequest speakingDetail,
        /** Short writing only: PASS or FAIL for each item of the review's checklist. */
        @Size(max = 100) List<@Valid @NotNull ChecklistJudgment> checklist,
        @Size(max = 4, message = "Bài viết chỉ có tối đa 4 KP của đề cần đánh giá.") List<@Valid @NotNull ChecklistJudgment> taskPoints
) {
    public CompleteHumanReviewRequest(BigDecimal band, List<Criterion> criteria, List<String> errorCodes, String feedback,
                                      List<Annotation> annotations, SpeakingReviewDetailRequest speakingDetail,
                                      List<ChecklistJudgment> checklist) {
        this(band, criteria, errorCodes, feedback, annotations, speakingDetail, checklist, null);
    }
    public CompleteHumanReviewRequest(BigDecimal band, List<Criterion> criteria, List<String> errorCodes, String feedback,
                                      List<Annotation> annotations, SpeakingReviewDetailRequest speakingDetail) {
        this(band, criteria, errorCodes, feedback, annotations, speakingDetail, null);
    }

    public CompleteHumanReviewRequest(BigDecimal band, List<Criterion> criteria, List<String> errorCodes, String feedback,
                                      List<Annotation> annotations) {
        this(band, criteria, errorCodes, feedback, annotations, null, null);
    }

    public record Criterion(@NotBlank String criterion,
                            @NotNull @DecimalMin("0.0") @DecimalMax("9.0") BigDecimal band,
                            @NotBlank String comment) {}

    /** An error the examiner marked in the essay; {@code errorCode} must be an error-type code. */
    public record Annotation(@NotBlank @Size(max = 500) String excerpt,
                             @NotNull @PositiveOrZero Integer start,
                             @NotNull @Positive Integer end,
                             @NotBlank @Size(max = 60) String errorCode,
                             @NotBlank @Size(max = 1000) String suggestion) {}

    /** The examiner's judgment of one checklist item: PASS or FAIL. */
    public record ChecklistJudgment(@NotBlank @Size(max = 120) String code,
                                    @NotNull(message = "Hãy chọn Đạt hoặc Chưa đạt.")
                                    @Pattern(regexp = "PASS|FAIL", message = "Hãy chọn Đạt hoặc Chưa đạt.") String judgment) {}

    /**
     * A review that sends a checklist is a short writing review and needs at least one judgment; every other review needs
     * its band, its criteria and its feedback. Whether the checklist matches the review's items is checked against the
     * stored review, not here.
     */
    @JsonIgnore
    @AssertTrue(message = "Bài chấm cần có điểm band, điểm từng tiêu chí và nhận xét; bài viết ngắn cần danh sách kiểm tra đã chấm.")
    public boolean isShapeValid() {
        if (checklist != null) return !checklist.isEmpty();
        return band != null && criteria != null && !criteria.isEmpty() && feedback != null && !feedback.isBlank();
    }

    public CompleteHumanReviewCommand toCommand() {
        return toCommand(null);
    }

    /** {@code speakingDetailJson} is {@link #speakingDetail()} as JSON, or null; the controller converts it. */
    public CompleteHumanReviewCommand toCommand(com.fasterxml.jackson.databind.JsonNode speakingDetailJson) {
        return new CompleteHumanReviewCommand(band,
                criteria == null ? null : criteria.stream()
                        .map(c -> new CompleteHumanReviewCommand.Criterion(c.criterion(), c.band(), c.comment()))
                        .toList(),
                errorCodes,
                annotations == null ? List.of() : annotations.stream()
                        .map(a -> new CompleteHumanReviewCommand.Annotation(a.excerpt(), a.start(), a.end(),
                                a.errorCode(), a.suggestion()))
                        .toList(),
                feedback, speakingDetailJson,
                checklist == null ? null : checklist.stream()
                        .map(item -> new CompleteHumanReviewCommand.ChecklistJudgment(item.code(), item.judgment()))
                        .toList(),
                taskPoints == null ? null : taskPoints.stream()
                        .map(item -> new CompleteHumanReviewCommand.ChecklistJudgment(item.code(), item.judgment()))
                        .toList());
    }
}
