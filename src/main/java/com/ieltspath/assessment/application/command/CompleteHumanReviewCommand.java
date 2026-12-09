package com.ieltspath.assessment.application.command;

import java.math.BigDecimal;
import java.util.List;

/**
 * An Examiner's finished independent review: the band, the band of each criterion, error codes, the errors marked in
 * the essay and written feedback. A short writing review has no band and no criteria: it carries the {@code checklist}
 * judgments, and a null {@code checklist} means the review is banded.
 */
public record CompleteHumanReviewCommand(BigDecimal band, List<Criterion> criteria, List<String> errorCodes,
                                         List<Annotation> annotations, String feedback,
                                         com.fasterxml.jackson.databind.JsonNode speakingDetail,
                                         List<ChecklistJudgment> checklist, List<ChecklistJudgment> taskPoints) {
    public CompleteHumanReviewCommand(BigDecimal band, List<Criterion> criteria, List<String> errorCodes,
                                      List<Annotation> annotations, String feedback,
                                      com.fasterxml.jackson.databind.JsonNode speakingDetail, List<ChecklistJudgment> checklist) {
        this(band, criteria, errorCodes, annotations, feedback, speakingDetail, checklist, null);
    }
    public CompleteHumanReviewCommand(BigDecimal band, List<Criterion> criteria, List<String> errorCodes,
                                      List<Annotation> annotations, String feedback,
                                      com.fasterxml.jackson.databind.JsonNode speakingDetail) {
        this(band, criteria, errorCodes, annotations, feedback, speakingDetail, null);
    }

    public CompleteHumanReviewCommand(BigDecimal band, List<Criterion> criteria, List<String> errorCodes,
                                      List<Annotation> annotations, String feedback) {
        this(band, criteria, errorCodes, annotations, feedback, null, null);
    }

    public record Criterion(String criterion, BigDecimal band, String comment) {}

    /** One error marked in the essay. {@code start} and {@code end} are UTF-16 offsets, {@code end} exclusive. */
    public record Annotation(String excerpt, int start, int end, String errorCode, String suggestion) {}

    /** The examiner's judgment of one checklist item: {@code PASS} or {@code FAIL}. */
    public record ChecklistJudgment(String code, String judgment) {}
}
