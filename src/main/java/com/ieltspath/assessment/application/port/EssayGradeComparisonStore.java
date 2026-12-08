package com.ieltspath.assessment.application.port;

import java.util.UUID;
import java.util.Collection;

public interface EssayGradeComparisonStore {
    /** Records the examiner half without overwriting an earlier or later LLM grade. */
    void recordExaminer(UUID attemptId, UUID resultId, UUID examinerId, Collection<UUID> assignedSubmissions);

    /** Records a standalone test review, retaining the frozen source submission and any preview grade. */
    void recordStandaloneExaminer(UUID submissionId, java.math.BigDecimal band,
                                 com.fasterxml.jackson.databind.JsonNode criteria, java.util.List<String> errorCodes,
                                 UUID examinerId);
}
