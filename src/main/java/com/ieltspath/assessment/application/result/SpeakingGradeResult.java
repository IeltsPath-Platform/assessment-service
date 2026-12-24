package com.ieltspath.assessment.application.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * What the grader answered for the Speaking of one attempt: a grade, or a terminal failure which lets Assessment complete
 * a partial result. Its JSON is stored as the feedback of the grade, so the names and the empty fields must stay as they are.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.ALWAYS)
public record SpeakingGradeResult(UUID attemptId, UUID userId, String status, BigDecimal band, List<Criterion> criteria,
                                  String summary, String rubricCode, Integer rubricVersion, String failureCode) {
    public SpeakingGradeResult { criteria = criteria == null ? List.of() : List.copyOf(criteria); }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Criterion(String code, BigDecimal band, String comment) { }
}
