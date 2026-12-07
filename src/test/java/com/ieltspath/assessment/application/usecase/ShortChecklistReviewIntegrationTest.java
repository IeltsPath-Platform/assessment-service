package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.ieltspath.assessment.application.port.ExaminerDirectory;
import com.ieltspath.assessment.infrastructure.client.AccessHumanGradingCreditClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A short writing answer is reviewed against its checklist: no rubric, no band, one PASS or FAIL per item. */
class ShortChecklistReviewIntegrationTest extends ExaminerIntegrationSupport {
    private static final String ANSWER = "The chart shows a steady rise in sales.";

    @MockitoBean AccessHumanGradingCreditClient credits;

    @BeforeEach
    void emptyReviews() {
        jdbc.update("DELETE FROM human_reviews WHERE grading_job_id IN "
                + "(SELECT id FROM grading_jobs WHERE human_review_submission_id IS NOT NULL)");
        jdbc.update("DELETE FROM grading_jobs WHERE human_review_submission_id IS NOT NULL");
        jdbc.update("DELETE FROM human_review_submissions");
        jdbc.update("DELETE FROM outbox_events WHERE event_type='assessment.human-review-completed.v1'");
        when(errorTypes.staffCodes()).thenReturn(Set.of("TENSE", "LINKER_MISUSE"));
        when(errorTypes.activeCodes()).thenReturn(Set.of("LINKER_MISUSE"));
        when(examinerDirectory.find(examiner)).thenReturn(Optional.of(new ExaminerDirectory.Examiner(examiner, true, 10)));
    }

    @Test
    void theExaminerSeesTheChecklistJudgesEveryItemAndTheLearnerReadsTheJudgments() throws Exception {
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");

        mvc.perform(get("/api/assessments/grading-jobs/{id}/essay", ids[1]).header("Authorization", "Bearer " + examinerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.task").value("SHORT"))
                .andExpect(jsonPath("$.essay").value(ANSWER))
                .andExpect(jsonPath("$.checklist.length()").value(2))
                .andExpect(jsonPath("$.checklist[0].code").value("OV_TREND"))
                .andExpect(jsonPath("$.checklist[0].criterion").value("States the overall trend"))
                .andExpect(jsonPath("$.checklist[1].code").value("DATA_FIG"))
                .andExpect(jsonPath("$.learnerId").doesNotExist());

        // The items may arrive in any order; the review keeps them in the checklist's order.
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                            .header("Authorization", "Bearer " + examinerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(shortBody(
                                    "[{\"code\":\"DATA_FIG\",\"judgment\":\"FAIL\"},{\"code\":\"OV_TREND\",\"judgment\":\"PASS\"}]")))
                    .andExpect(status().isNoContent());
        }

        assertEquals(1, count("SELECT count(*) FROM human_review_submissions WHERE id=? AND band IS NULL AND criteria IS NULL "
                + "AND checklist IS NOT NULL", ids[0]));
        assertEquals(json.readTree("[{\"code\":\"OV_TREND\",\"judgment\":\"PASS\"},{\"code\":\"DATA_FIG\",\"judgment\":\"FAIL\"}]"),
                json.readTree(jdbc.queryForObject("SELECT checklist::text FROM human_review_submissions WHERE id=?",
                        String.class, ids[0])));

        mvc.perform(get("/internal/assessments/human-reviews/{id}", ids[0])
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.band").doesNotExist())
                .andExpect(jsonPath("$.criteria").doesNotExist())
                .andExpect(jsonPath("$.checklist.length()").value(2))
                .andExpect(jsonPath("$.checklist[0].code").value("OV_TREND"))
                .andExpect(jsonPath("$.checklist[0].judgment").value("PASS"))
                .andExpect(jsonPath("$.checklist[1].judgment").value("FAIL"));
    }

    @Test
    void theGradeIsPublishedToLearningOnceWithTheChecklistAndNoBands() throws Exception {
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                            .header("Authorization", "Bearer " + examinerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(shortBody(
                                    "[{\"code\":\"OV_TREND\",\"judgment\":\"PASS\"},{\"code\":\"DATA_FIG\",\"judgment\":\"FAIL\"}]")))
                    .andExpect(status().isNoContent());
        }

        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.human-review-completed.v1'"),
                "a repeated completion publishes nothing new");
        String payload = jdbc.queryForObject(
                "SELECT payload::text FROM outbox_events WHERE event_type='assessment.human-review-completed.v1'", String.class);
        JsonNode event = json.readTree(payload);
        assertEquals(learner.toString(), event.get("learnerId").asText());
        assertEquals(ids[0].toString(), event.get("reviewSubmissionId").asText());
        assertEquals(json.readTree("[]"), event.get("criteria"));
        assertEquals(json.readTree("[{\"code\":\"OV_TREND\",\"judgment\":\"PASS\"},{\"code\":\"DATA_FIG\",\"judgment\":\"FAIL\"}]"),
                event.get("checklist"));
        assertEquals(Set.of("eventId", "eventType", "occurredAt", "learnerId", "reviewSubmissionId", "sourceSubmissionId",
                "criteria", "errorCodes", "checklist"), json.convertValue(event, java.util.Map.class).keySet());
        assertFalse(payload.contains(ANSWER), "the event must not carry the answer");
        assertFalse(payload.contains("States the overall trend"), "the event must not carry the criterion text");
    }

    @Test
    void aChecklistThatDoesNotJudgeEveryItemOnceIsRefusedAndNothingIsStored() throws Exception {
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        for (String checklist : new String[] {
                "[{\"code\":\"OV_TREND\",\"judgment\":\"PASS\"}]",
                "[{\"code\":\"OV_TREND\",\"judgment\":\"PASS\"},{\"code\":\"OV_TREND\",\"judgment\":\"FAIL\"}]",
                "[{\"code\":\"OV_TREND\",\"judgment\":\"PASS\"},{\"code\":\"MADE_UP\",\"judgment\":\"PASS\"}]"}) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                            .header("Authorization", "Bearer " + examinerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(shortBody(checklist)))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code").value("CHECKLIST_INCOMPLETE"));
        }
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE checklist IS NOT NULL"));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.human-review-completed.v1'"));
    }

    @Test
    void aJudgmentOtherThanPassOrFailAndAnEmptyChecklistAreRefused() throws Exception {
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        for (String checklist : new String[] {
                "[{\"code\":\"OV_TREND\",\"judgment\":\"MAYBE\"},{\"code\":\"DATA_FIG\",\"judgment\":\"PASS\"}]", "[]"}) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                            .header("Authorization", "Bearer " + examinerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(shortBody(checklist)))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE checklist IS NOT NULL"));
    }

    @Test
    void aShortReviewTakesNoBandAndABandedReviewTakesNoChecklist() throws Exception {
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"band":6.5,"criteria":[{"criterion":"GRA","band":6.0,"comment":"Clear."}],
                                 "errorCodes":[],"feedback":"Fine."}
                                """))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"band":6.5,"criteria":[{"criterion":"GRA","band":6.0,"comment":"Clear."}],
                                 "errorCodes":[],"feedback":"Fine.",
                                 "checklist":[{"code":"OV_TREND","judgment":"PASS"},{"code":"DATA_FIG","judgment":"PASS"}]}
                                """))
                .andExpect(status().isBadRequest());
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE band IS NOT NULL OR checklist IS NOT NULL"));

        UUID bandedJob = requestBandedAndClaim();
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", bandedJob)
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(shortBody(
                                "[{\"code\":\"OV_TREND\",\"judgment\":\"PASS\"}]")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aShortReviewNeedsItsChecklistToBeRequestedAndAnyOtherTaskNeedsItsRubric() throws Exception {
        String learnerToken = internalToken(learner, "CUSTOMER");
        mvc.perform(post("/internal/assessments/human-reviews").header("Authorization", "Bearer " + learnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewRequest("SHORT", "{\"stem\":\"Describe the chart.\"}", null)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/internal/assessments/human-reviews").header("Authorization", "Bearer " + learnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewRequest("SHORT", "{\"stem\":\"Describe the chart.\",\"checklist\":["
                                + "{\"code\":\"A\",\"criterion\":\"x\"},{\"code\":\"A\",\"criterion\":\"y\"}]}", null)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/internal/assessments/human-reviews").header("Authorization", "Bearer " + learnerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewRequest("TASK_2", "{\"stem\":\"Discuss both views.\"}", null)))
                .andExpect(status().isBadRequest());
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions"));
    }

    private static final String CHECKLIST = "{\"stem\":\"Describe the chart.\",\"checklist\":["
            + "{\"code\":\"OV_TREND\",\"criterion\":\"States the overall trend\"},"
            + "{\"code\":\"DATA_FIG\",\"criterion\":\"Quotes a figure\"}]}";

    private String reviewRequest(String task, String promptSnapshot, String rubric) {
        return """
                {"requestId":"%s","learnerId":"%s","sourceSubmissionId":"%s","source":"PRACTICE",
                 "task":"%s","promptSnapshot":%s,"essay":"%s"%s,"examinerId":"%s"}
                """.formatted(UUID.randomUUID(), learner, UUID.randomUUID(), task, promptSnapshot, ANSWER,
                rubric == null ? "" : ",\"rubric\":" + rubric, examiner);
    }

    /** Requests a short writing review as the learner and claims its job as the examiner; returns [reviewId, jobId]. */
    private UUID[] requestAndClaim() throws Exception {
        return requestAndClaim(reviewRequest("SHORT", CHECKLIST, null));
    }

    private UUID requestBandedAndClaim() throws Exception {
        return requestAndClaim(reviewRequest("TASK_2", "{\"stem\":\"Discuss both views.\"}",
                "{\"code\":\"IELTS_WRITING_TASK_2\",\"version\":1,\"criteria\":[{\"code\":\"TR\"}]}"))[1];
    }

    private UUID[] requestAndClaim(String request) throws Exception {
        String accepted = mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        UUID reviewId = UUID.fromString(json.readTree(accepted).get("reviewSubmissionId").asText());
        UUID jobId = jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=?", UUID.class, reviewId);
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", jobId)
                        .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER")))
                .andExpect(status().isOk());
        return new UUID[] {reviewId, jobId};
    }

    private static String shortBody(String checklist) {
        return "{\"errorCodes\":[],\"checklist\":" + checklist + "}";
    }
}
