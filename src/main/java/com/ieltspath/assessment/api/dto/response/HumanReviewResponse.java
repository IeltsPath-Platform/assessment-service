package com.ieltspath.assessment.api.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.ieltspath.assessment.application.port.HumanReviewStore;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** {@code checklist} is the examiner's PASS/FAIL per item of a short writing review, which has no band or criteria. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HumanReviewResponse(UUID requestId, UUID reviewSubmissionId, String status, BigDecimal band,
                                 JsonNode criteria, List<String> errorCodes, String feedback, JsonNode annotations,
                                 UUID examinerId, JsonNode speakingDetail, JsonNode checklist, boolean systemSent,
                                 JsonNode taskPoints) {
    public static HumanReviewResponse created(HumanReviewStore.Review review, boolean systemSent) {
        return new HumanReviewResponse(review.requestId(), review.reviewSubmissionId(), review.status(), null,
                null, null, null, null, null, null, null, systemSent, null);
    }

    public static HumanReviewResponse result(HumanReviewStore.ReviewResult result) {
        return new HumanReviewResponse(null, result.reviewSubmissionId(), result.status(), result.band(),
                result.criteria(), result.errorCodes(), result.feedback(), result.annotations(), result.examinerId(),
                result.speakingDetail(), result.checklist(), result.systemSent(), result.taskPoints());
    }
}
