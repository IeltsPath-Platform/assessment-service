package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.ieltspath.assessment.application.exception.ContentUnavailableException;
import com.ieltspath.assessment.application.port.ExaminerDirectory;
import com.ieltspath.assessment.infrastructure.client.AccessHumanGradingCreditClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class HumanReviewFlowIntegrationTest extends ExaminerIntegrationSupport {
    private static final String ESSAY = "My independent practice essay.";
    // "independent practice" is ESSAY[3, 23) and "essay" is ESSAY[24, 29).
    private static final String MARKED_ERRORS = """
            [{"excerpt":"independent practice","start":3,"end":23,"errorCode":"TENSE","suggestion":"practised alone"},
             {"excerpt":"essay","start":24,"end":29,"errorCode":"LINKER_MISUSE","suggestion":"text"}]
            """;

    @MockitoBean AccessHumanGradingCreditClient credits;

    /** The tests share one database, so each starts without the reviews of the others. */
    @BeforeEach
    void emptyReviews() {
        jdbc.update("DELETE FROM human_reviews WHERE grading_job_id IN "
                + "(SELECT id FROM grading_jobs WHERE human_review_submission_id IS NOT NULL)");
        jdbc.update("DELETE FROM grading_jobs WHERE human_review_submission_id IS NOT NULL");
        jdbc.update("DELETE FROM human_review_submissions");
    }

    /** TENSE is active but still in review; LINKER_MISUSE is approved. */
    @BeforeEach
    void catalog() {
        when(errorTypes.staffCodes()).thenReturn(Set.of("TENSE", "LINKER_MISUSE"));
        when(errorTypes.activeCodes()).thenReturn(Set.of("LINKER_MISUSE"));
        when(examinerDirectory.find(examiner)).thenReturn(Optional.of(new ExaminerDirectory.Examiner(examiner, true, 10)));
    }

    @Test
    void standaloneReviewUsesInternalApiQueueAndSeparateHumanResult() throws Exception {
        UUID requestId = UUID.randomUUID();
        UUID sourceSubmissionId = UUID.randomUUID();
        String request = reviewRequest(requestId, sourceSubmissionId);
        String learnerToken = internalToken(learner, "CUSTOMER");
        String examinerToken = internalToken(examiner, "EXAMINER");

        String accepted = mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + learnerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.band").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        JsonNode acceptedJson = json.readTree(accepted);
        UUID reviewId = UUID.fromString(acceptedJson.get("reviewSubmissionId").asText());

        mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + learnerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.reviewSubmissionId").value(reviewId.toString()));
        assertEquals(1, count("SELECT count(*) FROM human_review_submissions"));
        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE human_review_submission_id=? AND grading_mode='HUMAN' AND reason='HUMAN_CREDIT' AND status='QUEUED'", reviewId));
        assertEquals(1, count("SELECT count(*) FROM human_reviews h JOIN grading_jobs j ON j.id=h.grading_job_id WHERE j.human_review_submission_id=? AND h.status='QUEUED'", reviewId));
        assertEquals(0, count("SELECT count(*) FROM assessment_attempts"));
        assertEquals(0, count("SELECT count(*) FROM assessment_results"));

        UUID jobId = jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=?", UUID.class, reviewId);
        mvc.perform(get("/api/assessments/grading-jobs").param("mode", "HUMAN").param("status", "QUEUED")
                        .header("Authorization", "Bearer " + examinerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].reason").value("HUMAN_CREDIT"))
                .andExpect(jsonPath("$.content[0].source").value("PRACTICE"));
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", jobId)
                        .header("Authorization", "Bearer " + examinerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attemptId").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get("/api/assessments/grading-jobs/{id}/essay", jobId)
                        .header("Authorization", "Bearer " + examinerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.essay").value(ESSAY))
                .andExpect(jsonPath("$.source").value("PRACTICE"))
                .andExpect(jsonPath("$.rubric.code").value("IELTS_WRITING_TASK_2"))
                // The chart the learner saw reaches the examiner; an entry without a url is not an image.
                .andExpect(jsonPath("$.images.length()").value(1))
                .andExpect(jsonPath("$.images[0].url").value("https://cdn.example/chart.png"))
                .andExpect(jsonPath("$.images[0].altText").value("Bar chart"))
                .andExpect(jsonPath("$.learnerId").doesNotExist());

        // Nothing is saved yet, so there is no draft to read.
        mvc.perform(get("/api/assessments/grading-jobs/{id}/human-review/draft", jobId)
                        .header("Authorization", "Bearer " + examinerToken))
                .andExpect(status().isNoContent());
        // Writing: the first draft opens the review, and only the examiner who claimed it can use the draft.
        mvc.perform(put("/api/assessments/grading-jobs/{id}/human-review/draft", jobId)
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"band\":6.0,\"feedback\":\"Half done\"}"))
                .andExpect(status().isNoContent());
        assertEquals(1, count("SELECT count(*) FROM human_reviews WHERE status='IN_REVIEW' AND draft_payload IS NOT NULL AND started_at IS NOT NULL AND draft_saved_at IS NOT NULL"));
        mvc.perform(get("/api/assessments/grading-jobs/{id}/human-review/draft", jobId)
                        .header("Authorization", "Bearer " + examinerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payload.feedback").value("Half done"))
                .andExpect(jsonPath("$.savedAt").exists());
        String otherExaminer = internalToken(UUID.randomUUID(), "EXAMINER");
        mvc.perform(put("/api/assessments/grading-jobs/{id}/human-review/draft", jobId)
                        .header("Authorization", "Bearer " + otherExaminer)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/assessments/grading-jobs/{id}/human-review/draft", jobId)
                        .header("Authorization", "Bearer " + otherExaminer))
                .andExpect(status().isForbidden());
        // The learner never sees the draft, and the review is still pending for them.
        mvc.perform(get("/internal/assessments/human-reviews/{id}", reviewId)
                        .header("Authorization", "Bearer " + learnerToken))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.feedback").doesNotExist());

        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", jobId)
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody(MARKED_ERRORS)))
                .andExpect(status().isNoContent());
        assertEquals(0, count("SELECT count(*) FROM human_reviews WHERE draft_payload IS NOT NULL OR draft_saved_at IS NOT NULL"));
        mvc.perform(get("/api/assessments/grading-jobs/{id}/human-review/draft", jobId)
                        .header("Authorization", "Bearer " + examinerToken))
                .andExpect(status().isNoContent());
        mvc.perform(put("/api/assessments/grading-jobs/{id}/human-review/draft", jobId)
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict());

        // The learner sees what the examiner wrote. A code still in review is hidden, the examiner's words stay.
        mvc.perform(get("/internal/assessments/human-reviews/{id}", reviewId)
                        .header("Authorization", "Bearer " + learnerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.band").value(6.5))
                .andExpect(jsonPath("$.criteria[0].criterion").value("grammar"))
                .andExpect(jsonPath("$.errorCodes.length()").value(1))
                .andExpect(jsonPath("$.errorCodes[0]").value("LINKER_MISUSE"))
                .andExpect(jsonPath("$.feedback").value("Develop the position."))
                .andExpect(jsonPath("$.annotations.length()").value(2))
                .andExpect(jsonPath("$.annotations[0].excerpt").value("independent practice"))
                .andExpect(jsonPath("$.annotations[0].suggestion").value("practised alone"))
                .andExpect(jsonPath("$.annotations[0].errorCode").doesNotExist())
                .andExpect(jsonPath("$.annotations[1].errorCode").value("LINKER_MISUSE"))
                .andExpect(jsonPath("$.graderUserId").doesNotExist());
        mvc.perform(get("/internal/assessments/human-reviews/{id}", reviewId)
                        .param("learnerId", learner.toString())
                        .header("Authorization", "Bearer " + internalToken(UUID.randomUUID(), "CUSTOMER")))
                .andExpect(status().isNotFound());
        assertEquals(0, count("SELECT count(*) FROM assessment_results"));
        // Both codes are stored: the code review only decides what a learner is shown.
        assertEquals(2, count("SELECT jsonb_array_length(annotations) FROM human_review_submissions WHERE id=?", reviewId));
    }

    /**
     * The examiner's grade reaches Learning as a human-review-completed event: criterion bands, and each error code with how
     * often the examiner marked it. The event repeats neither the essay nor any comment, and a repeated completion adds none.
     */
    @Test
    void theGradeIsPublishedToLearningOnceWithCountedErrorCodesAndNoText() throws Exception {
        jdbc.update("DELETE FROM outbox_events WHERE event_type='assessment.human-review-completed.v1'");
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        String twoLinkerMarks = """
                [{"excerpt":"My","start":0,"end":2,"errorCode":"LINKER_MISUSE","suggestion":"Thus"},
                 {"excerpt":"independent practice","start":3,"end":23,"errorCode":"TENSE","suggestion":"practised alone"},
                 {"excerpt":"essay","start":24,"end":29,"errorCode":"LINKER_MISUSE","suggestion":"text"}]
                """;
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                            .header("Authorization", "Bearer " + examinerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(completeBody(twoLinkerMarks)))
                    .andExpect(status().isNoContent());
        }

        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.human-review-completed.v1'"),
                "a repeated completion publishes nothing new");
        String payload = jdbc.queryForObject(
                "SELECT payload::text FROM outbox_events WHERE event_type='assessment.human-review-completed.v1'", String.class);
        var event = json.readTree(payload);
        assertEquals(learner.toString(), event.get("learnerId").asText());
        assertEquals(ids[0].toString(), event.get("reviewSubmissionId").asText());
        assertEquals(jdbc.queryForObject("SELECT source_submission_id::text FROM human_review_submissions WHERE id=?",
                String.class, ids[0]), event.get("sourceSubmissionId").asText());
        assertEquals(json.readTree("""
                [{"criterion":"grammar","band":6.0},{"criterion":"taskResponse","band":6.5},
                 {"criterion":"coherence","band":6.5},{"criterion":"lexical","band":7.0}]
                """), event.get("criteria"));
        assertEquals(json.readTree("[{\"code\":\"LINKER_MISUSE\",\"count\":2},{\"code\":\"TENSE\",\"count\":1}]"),
                event.get("errorCodes"), "counted from the marks, most frequent first");
        assertEquals(Set.of("eventId", "eventType", "occurredAt", "learnerId", "reviewSubmissionId", "sourceSubmissionId",
                "criteria", "errorCodes"), json.convertValue(event, java.util.Map.class).keySet());
        for (String text : List.of("My independent practice essay", "independent practice", "Develop the position", "Clear.",
                "practised alone", "Thus")) {
            assertFalse(payload.contains(text), "the event must not carry " + text);
        }
    }

    @Test
    void completingAgainRepeatsTheSameReviewButNotAnotherOne() throws Exception {
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody(MARKED_ERRORS)))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody(MARKED_ERRORS)))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody("[]")))
                .andExpect(status().isConflict());
    }

    @Test
    void theLearnerIsToldOnceWhenTheExaminerFinishesAndSeesTheBandInTheirList() throws Exception {
        jdbc.update("DELETE FROM outbox_events WHERE event_type='assessment.grading-completed.v1'");
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        String learnerToken = internalToken(learner, "CUSTOMER");
        mvc.perform(get("/api/assessments/grading-jobs/mine").header("Authorization", "Bearer " + learnerToken))
                .andExpect(jsonPath("$[0].state").value("WAITING")).andExpect(jsonPath("$[0].band").doesNotExist());
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.grading-completed.v1'"),
                "nothing to tell while the examiner has only a draft or has not finished");

        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                            .header("Authorization", "Bearer " + examinerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(completeBody(MARKED_ERRORS)))
                    .andExpect(status().isNoContent());
        }

        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.grading-completed.v1'"),
                "a repeated completion does not tell the learner again");
        var event = json.readTree(jdbc.queryForObject(
                "SELECT payload::text FROM outbox_events WHERE event_type='assessment.grading-completed.v1'", String.class));
        assertEquals(learner.toString(), event.get("learnerId").asText());
        assertEquals(ids[1].toString(), event.get("gradingJobId").asText());
        assertEquals(ids[0].toString(), event.get("reviewSubmissionId").asText());
        assertEquals("WRITING", event.get("skill").asText());
        // The notice carries no grade, comment or essay text, and does not name the examiner.
        assertEquals(Set.of("eventId", "eventType", "occurredAt", "learnerId", "gradingJobId", "reviewSubmissionId", "skill"),
                json.convertValue(event, java.util.Map.class).keySet());

        mvc.perform(get("/api/assessments/grading-jobs/mine").header("Authorization", "Bearer " + learnerToken))
                .andExpect(jsonPath("$[0].state").value("COMPLETED"))
                .andExpect(jsonPath("$[0].reviewSubmissionId").value(ids[0].toString()))
                .andExpect(jsonPath("$[0].band").value(6.5))
                .andExpect(jsonPath("$[0].completedAt").exists());
    }

    @Test
    void anErrorCodeOutsideTheCatalogIsRejectedAndNothingIsStored() throws Exception {
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody("[{\"excerpt\":\"essay\",\"start\":24,\"end\":29,"
                                + "\"errorCode\":\"MADE_UP\",\"suggestion\":\"text\"}]")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNKNOWN_ERROR_CODE"));
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE band IS NOT NULL"));
    }

    /** A Speaking code names a trap point of speaking, so marking an essay with one is refused even though the catalogue lists it. */
    @Test
    void anEssayCannotBeMarkedWithASpeakingErrorCode() throws Exception {
        when(errorTypes.staffCodes()).thenReturn(Set.of("TENSE", "LINKER_MISUSE", "SPK_TENSE_ERROR"));
        UUID[] ids = requestAndClaim();
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody("[{\"excerpt\":\"essay\",\"start\":24,\"end\":29,"
                                + "\"errorCode\":\"SPK_TENSE_ERROR\",\"suggestion\":\"text\"}]")))
                .andExpect(status().isBadRequest());
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE band IS NOT NULL"));
    }

    @Test
    void aMarkedErrorMustQuoteTheEssayAtItsPosition() throws Exception {
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        for (String annotation : new String[] {
                "{\"excerpt\":\"practice\",\"start\":3,\"end\":23,\"errorCode\":\"TENSE\",\"suggestion\":\"x\"}",
                "{\"excerpt\":\"essay.\",\"start\":24,\"end\":99,\"errorCode\":\"TENSE\",\"suggestion\":\"x\"}"}) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                            .header("Authorization", "Bearer " + examinerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(completeBody("[" + annotation + "]")))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE band IS NOT NULL"));
    }

    @Test
    void replacingALateExaminerStartsTheNewOneWithoutTheOldDraft() throws Exception {
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        mvc.perform(put("/api/assessments/grading-jobs/{id}/human-review/draft", ids[1])
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"feedback\":\"private notes\"}"))
                .andExpect(status().isNoContent());

        UUID next = UUID.randomUUID();
        when(examinerDirectory.find(next)).thenReturn(Optional.of(new ExaminerDirectory.Examiner(next, true, 10)));
        jdbc.update("UPDATE grading_jobs SET requested_at=CURRENT_TIMESTAMP-INTERVAL '49 hours' WHERE id=?", ids[1]);
        mvc.perform(post("/api/assessments/grading-jobs/{id}/examiner", ids[1])
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"examinerId\":\"" + next + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("WAITING"))
                .andExpect(jsonPath("$.examinerId").value(next.toString()));
        assertEquals(0, count("SELECT count(*) FROM human_reviews WHERE draft_payload IS NOT NULL"));

        String nextToken = internalToken(next, "EXAMINER");
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", ids[1]).header("Authorization", "Bearer " + nextToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/assessments/grading-jobs/{id}/human-review/draft", ids[1])
                        .header("Authorization", "Bearer " + nextToken))
                .andExpect(status().isNoContent());
        // The first examiner no longer holds the job, its draft or the right to claim it again.
        mvc.perform(get("/api/assessments/grading-jobs/{id}/human-review/draft", ids[1])
                        .header("Authorization", "Bearer " + examinerToken))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", ids[1]).header("Authorization", "Bearer " + examinerToken))
                .andExpect(status().isConflict());
    }

    @Test
    void aDraftMustBeAnObjectAndSmall() throws Exception {
        UUID[] ids = requestAndClaim();
        String examinerToken = internalToken(examiner, "EXAMINER");
        mvc.perform(put("/api/assessments/grading-jobs/{id}/human-review/draft", ids[1])
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("[1]"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/assessments/grading-jobs/{id}/human-review/draft", ids[1])
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"feedback\":\"" + "a".repeat(210_000) + "\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/assessments/grading-jobs/{id}/human-review/draft", UUID.randomUUID())
                        .header("Authorization", "Bearer " + examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        assertEquals(0, count("SELECT count(*) FROM human_reviews WHERE draft_payload IS NOT NULL"));
    }

    @Test
    void aLearnerStillReadsTheReviewWhenTheCatalogIsDownButSeesNoCode() throws Exception {
        UUID[] ids = requestAndClaim();
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER"))
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody(MARKED_ERRORS)))
                .andExpect(status().isNoContent());
        when(errorTypes.activeCodes()).thenThrow(new ContentUnavailableException("Content Service is down"));
        mvc.perform(get("/internal/assessments/human-reviews/{id}", ids[0])
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.errorCodes.length()").value(0))
                .andExpect(jsonPath("$.annotations[0].excerpt").value("independent practice"))
                .andExpect(jsonPath("$.annotations[0].errorCode").doesNotExist())
                .andExpect(jsonPath("$.annotations[1].errorCode").doesNotExist());
    }

    @Test
    void nothingIsGradedOrDraftedAfterTheLearnerCancelledTheRequest() throws Exception {
        UUID[] ids = requestAndClaim();
        UUID jobId = ids[1];
        String examinerToken = "Bearer " + internalToken(examiner, "EXAMINER");
        jdbc.update("UPDATE grading_jobs SET status='CANCELLED' WHERE id=?", jobId);

        mvc.perform(put("/api/assessments/grading-jobs/{id}/human-review/draft", jobId).header("Authorization", examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"band\":6.0}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", jobId).header("Authorization", examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody("[]")))
                .andExpect(status().isConflict());
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE band IS NOT NULL"));
        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE id=? AND status='CANCELLED'", jobId));
    }

    @Test
    void internalEndpointsRequireGatewaySignedJwt() throws Exception {
        mvc.perform(post("/internal/assessments/human-reviews")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    private String reviewRequest(UUID requestId, UUID sourceSubmissionId) {
        return """
                {"requestId":"%s","learnerId":"%s","sourceSubmissionId":"%s","source":"PRACTICE",
                 "task":"TASK_2","promptSnapshot":{"stem":"Discuss both views.",
                   "images":[{"url":"https://cdn.example/chart.png","altText":"Bar chart"},{"altText":"no url"}]},
                 "essay":"%s",
                 "rubric":{"code":"IELTS_WRITING_TASK_2","version":1,"criteria":[{"code":"TR"}]},
                 "examinerId":"%s"}
                """.formatted(requestId, learner, sourceSubmissionId, ESSAY, examiner);
    }

    @Test
    void longReviewRequiresEveryTaskPointAndKeepsJudgmentsInThePromptOrder() throws Exception {
        var point = UUID.randomUUID().toString();
        var second = UUID.randomUUID().toString();
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(reviewRequest(UUID.randomUUID(), UUID.randomUUID()));
        ((com.fasterxml.jackson.databind.node.ObjectNode) request.get("promptSnapshot")).set("taskPoints", json.readTree(
                "[{\"code\":\"" + point + "\",\"criterion\":\"States a position\"},{\"code\":\"" + second + "\",\"criterion\":\"Supports the position\"}]"));
        var response = mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(request.toString()))
                .andExpect(status().isAccepted()).andReturn().getResponse();
        var reviewId = UUID.fromString(json.readTree(response.getContentAsString()).path("reviewSubmissionId").asText());
        var jobId = jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=?", UUID.class, reviewId);
        var token = "Bearer " + internalToken(examiner, "EXAMINER");
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", jobId).header("Authorization", token)).andExpect(status().isOk());
        mvc.perform(get("/api/assessments/grading-jobs/{id}/essay", jobId).header("Authorization", token))
                .andExpect(jsonPath("$.taskPoints[0].code").value(point));
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", jobId).header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody("[]")))
                .andExpect(status().isBadRequest());
        var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(completeBody("[]"));
        for (String invalid : List.of(
                "[{\"code\":\"" + point + "\",\"judgment\":\"PASS\"}]",
                "[{\"code\":\"" + point + "\",\"judgment\":\"PASS\"},{\"code\":\"" + point + "\",\"judgment\":\"FAIL\"}]",
                "[{\"code\":\"" + point + "\",\"judgment\":\"PASS\"},{\"code\":\"" + UUID.randomUUID() + "\",\"judgment\":\"FAIL\"}]",
                "[{\"code\":\"" + point + "\",\"judgment\":\"PASS\"},{\"code\":\"" + second + "\",\"judgment\":\"MAYBE\"}]")) {
            body.set("taskPoints", json.readTree(invalid));
            var rejected = mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", jobId).header("Authorization", token)
                            .contentType(MediaType.APPLICATION_JSON).content(body.toString()))
                    .andExpect(status().isBadRequest()).andReturn().getResponse();
            org.junit.jupiter.api.Assertions.assertTrue(rejected.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)
                    .contains(invalid.contains("MAYBE") ? "Hãy chọn Đạt hoặc Chưa đạt." : "KP"));
        }
        body.set("taskPoints", json.readTree("[{\"code\":\"" + second + "\",\"judgment\":\"FAIL\"},{\"code\":\"" + point + "\",\"judgment\":\"PASS\"}]"));
        for (int repeat = 0; repeat < 2; repeat++) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", jobId).header("Authorization", token)
                            .contentType(MediaType.APPLICATION_JSON).content(body.toString())).andExpect(status().isNoContent());
            body.set("taskPoints", json.readTree("[{\"code\":\"" + point + "\",\"judgment\":\"PASS\"},{\"code\":\"" + second + "\",\"judgment\":\"FAIL\"}]"));
        }
        mvc.perform(get("/internal/assessments/human-reviews/{id}", reviewId)
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER")))
                .andExpect(jsonPath("$.band").value(6.5))
                .andExpect(jsonPath("$.taskPoints[0].code").value(point))
                .andExpect(jsonPath("$.taskPoints[0].criterion").value("States a position"))
                .andExpect(jsonPath("$.taskPoints[1].judgment").value("FAIL"));
        var event = json.readTree(jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE event_type='assessment.human-review-completed.v1' AND aggregate_id=?",
                String.class, reviewId.toString()));
        assertEquals(point, event.path("taskPoints").get(0).path("code").asText());
        assertFalse(event.toString().contains("States a position"));
    }

    @Test
    void aReviewWithoutTaskPointsRefusesExtraJudgments() throws Exception {
        var ids = requestAndClaim();
        var body = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(completeBody("[]"));
        body.set("taskPoints", json.readTree("[{\"code\":\"" + UUID.randomUUID() + "\",\"judgment\":\"PASS\"}]"));
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER"))
                        .contentType(MediaType.APPLICATION_JSON).content(body.toString())).andExpect(status().isBadRequest());
    }

    @Test
    void taskPointSnapshotsRejectUnsupportedSourcesAndMalformedPoints() throws Exception {
        String point = UUID.randomUUID().toString();
        var request = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(reviewRequest(UUID.randomUUID(), UUID.randomUUID()));
        var prompt = (com.fasterxml.jackson.databind.node.ObjectNode) request.get("promptSnapshot");
        for (String invalid : List.of("[]", "{}",
                "[{\"code\":\"1-1-1-1-1\",\"criterion\":\"Position\"}]",
                "[{\"code\":\"" + point + "\",\"criterion\":\"\"}]",
                "[{\"code\":\"" + point + "\",\"criterion\":\"Position\"},{\"code\":\"" + point + "\",\"criterion\":\"Position\"}]")) {
            prompt.set("taskPoints", json.readTree(invalid));
            mvc.perform(post("/internal/assessments/human-reviews")
                            .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                            .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isBadRequest());
        }
        var points = prompt.putArray("taskPoints");
        for (int i = 0; i < 5; i++) points.addObject().put("code", UUID.randomUUID().toString()).put("criterion", "Position");
        mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isBadRequest());
        points.remove(4);
        for (String source : List.of("TEST", "MOCK")) {
            request.put("source", source);
            mvc.perform(post("/internal/assessments/human-reviews")
                            .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                            .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isBadRequest());
        }
        request.put("source", "PRACTICE");
        for (String task : List.of("SHORT", "SPEAKING")) {
            request.put("task", task);
            if (task.equals("SPEAKING")) request.put("skill", "SPEAKING");
            mvc.perform(post("/internal/assessments/human-reviews")
                            .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                            .contentType(MediaType.APPLICATION_JSON).content(request.toString())).andExpect(status().isBadRequest());
        }
    }

    /** Requests a review as the learner and claims its job as the examiner; returns [reviewId, jobId]. */
    private UUID[] requestAndClaim() throws Exception {
        String accepted = mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reviewRequest(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        UUID reviewId = UUID.fromString(json.readTree(accepted).get("reviewSubmissionId").asText());
        UUID jobId = jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=?", UUID.class, reviewId);
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", jobId)
                        .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER")))
                .andExpect(status().isOk());
        return new UUID[] {reviewId, jobId};
    }

    @Test
    void invalidCriteriaNeverFinishTheReviewOrEmitMasteryEvidence() throws Exception {
        UUID[] ids = requestAndClaim();
        String token = "Bearer " + internalToken(examiner, "EXAMINER");
        var valid = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(completeBody("[]"));
        var original = (com.fasterxml.jackson.databind.node.ArrayNode) valid.get("criteria");
        var unknown = original.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) unknown.get(0)).put("criterion", "MADE_UP");
        var duplicate = original.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) duplicate.get(0)).put("criterion", "lexical");
        var missing = original.deepCopy();
        missing.remove(0);
        var nullItem = original.deepCopy();
        nullItem.set(0, json.nullNode());
        for (var criteria : java.util.List.of(unknown, duplicate, missing, nullItem)) {
            var invalid = valid.deepCopy();
            invalid.set("criteria", criteria);
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                            .header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                            .content(invalid.toString()))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE id=? AND band IS NOT NULL", ids[0]));
        assertEquals(0, count("SELECT count(*) FROM grading_jobs WHERE id=? AND status='COMPLETED'", ids[1]));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.human-review-completed.v1' AND aggregate_id=?", ids[0].toString()));
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(valid.toString()))
                .andExpect(status().isNoContent());
        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.human-review-completed.v1' AND aggregate_id=?", ids[0].toString()));
    }

    private static String completeBody(String annotations) {
        return """
                {"band":6.5,"criteria":[{"criterion":"grammar","band":6.0,"comment":"Clear."},
                 {"criterion":"taskResponse","band":6.5,"comment":"Clear."},
                 {"criterion":"coherence","band":6.5,"comment":"Clear."},
                 {"criterion":"lexical","band":7.0,"comment":"Clear."}],
                 "errorCodes":["LINKER_MISUSE","TENSE"],"feedback":"Develop the position.",
                 "annotations":%s}
                """.formatted(annotations);
    }
}
