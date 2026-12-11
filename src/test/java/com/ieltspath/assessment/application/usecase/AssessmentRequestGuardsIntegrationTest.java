package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.exception.EntitlementUnavailableException;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.LearnerEntitlement;
import com.ieltspath.assessment.domain.vo.PlacementPool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AssessmentRequestGuardsIntegrationTest extends ExaminerIntegrationSupport {
    @MockitoBean LearnerEntitlement entitlement;

    @ParameterizedTest
    @ValueSource(strings = {"PRACTICE_TEST", "TOPIC_TEST", "COURSE_TEST", "PLACEMENT_TEST"})
    void freeLearnerCannotCreateAnyPremiumTaggedAttemptOverHttp(String type) throws Exception {
        UUID version = offer(type, "PREMIUM_CONTENT");
        when(entitlement.premium()).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return false;
        });

        mvc.perform(post("/api/assessments/attempts").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(version)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.details.code").value("PREMIUM_REQUIRED"));

        assertNoAttempt(version);
    }

    @Test
    void unavailableAccessReturns503WithoutCreatingAnAttempt() throws Exception {
        UUID version = offer("TOPIC_TEST", "PREMIUM_CONTENT");
        when(entitlement.premium()).thenThrow(new EntitlementUnavailableException(null));

        mvc.perform(post("/api/assessments/attempts").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(version)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.details.code").value("ENTITLEMENT_UNAVAILABLE"));
        assertNoAttempt(version);
    }

    @Test
    void premiumLearnerStartsAndReadsTheOwnedSnapshotAfterTheExternalCheck() throws Exception {
        UUID version = offer("TOPIC_TEST", "PREMIUM_CONTENT");
        when(entitlement.premium()).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return true;
        });

        String response = mvc.perform(post("/api/assessments/attempts").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(version)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String attemptId = json.readTree(response).get("id").asText();
        mvc.perform(get("/api/assessments/attempts/{id}/structure", attemptId).header("Authorization", bearer()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/assessments/attempts/{id}/structure", attemptId)
                        .header("Authorization", "Bearer " + internalToken(UUID.randomUUID(), "CUSTOMER")))
                .andExpect(status().isNotFound());
        verify(entitlement).premium();
    }

    @Test
    void untaggedAttemptStillStartsWithoutAccess() throws Exception {
        UUID version = offer("TOPIC_TEST", null);
        mvc.perform(post("/api/assessments/attempts").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(version)))
                .andExpect(status().isCreated());
        verifyNoInteractions(entitlement);
    }

    @Test
    void actualRoutesRejectUnknownPathsAndMalformedInputWithClientStatuses() throws Exception {
        mvc.perform(get("/api/assessments/unknown/path").header("Authorization", bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Không tìm thấy đường dẫn được yêu cầu."));
        mvc.perform(get("/api/assessments/attempts/not-a-uuid").header("Authorization", bearer()))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/assessments/attempts").header("Authorization", bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(body(UUID.randomUUID()).replace("STANDARD", "UNKNOWN")))
                .andExpect(status().isBadRequest());
    }

    private UUID offer(String type, String feature) {
        UUID version = UUID.randomUUID();
        var item = new ContentPackageProvider.Item(UUID.randomUUID(), 1, "Which option is correct?",
                List.of(new ContentPackageProvider.Option("A", "First", 1)),
                Map.of("version", 1, "type", "CHOICE", "correct", "A"), "Explanation", BigDecimal.ONE, List.of());
        var section = new ContentPackageProvider.Section(UUID.randomUUID(), "Reading", "READING", "Choose an answer.",
                1, "Passage", null, List.of(item));
        when(content.findPackageVersion(version)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return Optional.of(new ContentPackageProvider.PackageVersion(version, UUID.randomUUID(), type,
                    List.of(section), "PLACEMENT_TEST".equals(type) ? PlacementPool.BAND_0_3 : null, feature));
        });
        return version;
    }

    private String bearer() throws Exception { return "Bearer " + internalToken(learner, "CUSTOMER"); }

    private static String body(UUID version) {
        return """
                {"packageVersionId":"%s","mode":"STANDARD","channel":"WEB"}
                """.formatted(version);
    }

    private void assertNoAttempt(UUID version) {
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM assessment_attempts WHERE package_version_id=?", Integer.class, version));
    }
}
