package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.ExaminerDirectory;
import com.ieltspath.assessment.infrastructure.client.AccessHumanGradingCreditClient;
import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.commonstorage.StoredObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The independent examiner review for a Speaking practice answer: recordings in, four criteria out. */
class SpeakingHumanReviewIntegrationTest extends ExaminerIntegrationSupport {
    @MockitoBean AccessHumanGradingCreditClient credits;
    @MockitoBean ObjectStorage storage;

    @BeforeEach
    void emptyReviews() {
        jdbc.update("DELETE FROM human_reviews WHERE grading_job_id IN "
                + "(SELECT id FROM grading_jobs WHERE human_review_submission_id IS NOT NULL)");
        jdbc.update("DELETE FROM grading_jobs WHERE human_review_submission_id IS NOT NULL");
        jdbc.update("DELETE FROM human_review_submissions");
        when(examinerDirectory.find(examiner)).thenReturn(Optional.of(new ExaminerDirectory.Examiner(examiner, true, 10)));
    }

    @Test
    void examinerListensToTheChosenRecordingsAndGradesTheFourCriteria() throws Exception {
        String key = "practice/" + learner + "/first.wav";
        when(storage.signedDownloadUrl(any(), eq(key), any(Duration.class))).thenReturn("https://signed.example/first");
        String learnerToken = "Bearer " + internalToken(learner, "CUSTOMER");
        String examinerToken = "Bearer " + internalToken(examiner, "EXAMINER");

        String accepted = mvc.perform(post("/internal/assessments/human-reviews").header("Authorization", learnerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(speakingRequest(UUID.randomUUID(), key)))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        UUID reviewId = UUID.fromString(json.readTree(accepted).get("reviewSubmissionId").asText());
        UUID jobId = jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=?", UUID.class, reviewId);
        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE id=? AND skill='SPEAKING' AND grading_mode='HUMAN' AND status='QUEUED'", jobId));

        // Before the examiner holds the job there is no recording to listen to.
        mvc.perform(get("/api/assessments/grading-jobs/{id}/recordings/0/url", jobId).header("Authorization", examinerToken))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", jobId).header("Authorization", examinerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.skill").value("SPEAKING"));

        // The examiner sees the questions and how long each answer is, never where the audio is stored.
        mvc.perform(get("/api/assessments/grading-jobs/{id}/essay", jobId).header("Authorization", examinerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skill").value("SPEAKING"))
                .andExpect(jsonPath("$.essay").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.recordings.length()").value(2))
                .andExpect(jsonPath("$.recordings[0].index").value(0))
                .andExpect(jsonPath("$.recordings[0].question").value("Do you work or study?"))
                .andExpect(jsonPath("$.recordings[0].durationMs").value(12000))
                .andExpect(jsonPath("$.recordings[0].objectKey").doesNotExist());

        mvc.perform(get("/api/assessments/grading-jobs/{id}/recordings/0/url", jobId).header("Authorization", examinerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").value("https://signed.example/first"));
        // Another examiner, or a position that does not exist, gets nothing.
        mvc.perform(get("/api/assessments/grading-jobs/{id}/recordings/0/url", jobId)
                        .header("Authorization", "Bearer " + internalToken(UUID.randomUUID(), "EXAMINER")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/assessments/grading-jobs/{id}/recordings/9/url", jobId).header("Authorization", examinerToken))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", jobId).header("Authorization", examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody("\"FC\",\"LR\",\"GRA\",\"PR\"")))
                .andExpect(status().isNoContent());

        mvc.perform(get("/internal/assessments/human-reviews/{id}", reviewId).header("Authorization", learnerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.band").value(6.5))
                .andExpect(jsonPath("$.criteria.length()").value(4));
    }

    /** The grade of a Speaking answer reaches Learning like a Writing one: the four criterion bands and no text; no codes chosen means none sent. */
    @Test
    void theSpeakingGradeIsPublishedToLearningOnceWithTheFourCriterionBands() throws Exception {
        jdbc.update("DELETE FROM outbox_events WHERE event_type='assessment.human-review-completed.v1'");
        UUID[] ids = requestAndClaimSpeaking();
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                            .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER"))
                            .contentType(MediaType.APPLICATION_JSON).content(completeBody("\"FC\",\"LR\",\"GRA\",\"PR\"")))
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
        assertEquals(4, event.get("criteria").size());
        assertEquals(0, event.get("errorCodes").size());
        assertEquals(false, payload.contains("Steady."), "the comments stay in Assessment");
    }

    /** The Speaking error codes the examiner heard travel with the grade, each once, so Learning can count them against their trap points. */
    @Test
    void theSpeakingErrorCodesTheExaminerChoseArePublishedWithTheGrade() throws Exception {
        when(errorTypes.staffCodes()).thenReturn(java.util.Set.of("SPK_TENSE_ERROR", "SPK_WORD_CHOICE"));
        jdbc.update("DELETE FROM outbox_events WHERE event_type='assessment.human-review-completed.v1'");
        UUID[] ids = requestAndClaimSpeaking();

        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeWithErrorCodes("\"SPK_WORD_CHOICE\",\"SPK_TENSE_ERROR\"")))
                .andExpect(status().isNoContent());

        String payload = jdbc.queryForObject(
                "SELECT payload::text FROM outbox_events WHERE event_type='assessment.human-review-completed.v1'", String.class);
        var codes = json.readTree(payload).get("errorCodes");
        assertEquals(2, codes.size());
        assertEquals("SPK_TENSE_ERROR", codes.get(0).get("code").asText(), "a tie goes to the alphabetically first code");
        assertEquals(1, codes.get(0).get("count").asInt());
        assertEquals("SPK_WORD_CHOICE", codes.get(1).get("code").asText());
    }

    @Test
    void aSpeakingReviewRefusesAnErrorCodeOfAnotherSkillAndAnUnknownOne() throws Exception {
        when(errorTypes.staffCodes()).thenReturn(java.util.Set.of("SPK_TENSE_ERROR", "TENSE"));
        UUID[] ids = requestAndClaimSpeaking();
        String examinerToken = "Bearer " + internalToken(examiner, "EXAMINER");

        for (String codes : new String[] {"\"TENSE\"", "\"SPK_TENSE_ERROR\",\"TENSE\""}) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1]).header("Authorization", examinerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(completeWithErrorCodes(codes)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1]).header("Authorization", examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeWithErrorCodes("\"SPK_NOT_A_CODE\"")))
                .andExpect(status().isUnprocessableEntity());
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE band IS NOT NULL"));
    }

    @Test
    void aRecordingOfAnotherLearnerIsRefused() throws Exception {
        String foreign = "practice/" + UUID.randomUUID() + "/stolen.wav";
        mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(speakingRequest(UUID.randomUUID(), foreign)))
                .andExpect(status().isBadRequest());
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions"));
    }

    @Test
    void aSpeakingReviewNeedsRecordingsAndAWritingReviewNeedsItsEssay() throws Exception {
        String token = "Bearer " + internalToken(learner, "CUSTOMER");
        mvc.perform(post("/internal/assessments/human-reviews").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"requestId":"%s","sourceSubmissionId":"%s","source":"PRACTICE","skill":"SPEAKING",
                                 "promptSnapshot":{"stem":"Part 1"},"rubric":{"code":"IELTS_SPEAKING"},
                                 "examinerId":"%s"}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID(), examiner)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/internal/assessments/human-reviews").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"requestId":"%s","sourceSubmissionId":"%s","source":"PRACTICE",
                                 "promptSnapshot":{"stem":"Part 1"},"rubric":{"code":"IELTS_WRITING_TASK_2"},
                                 "examinerId":"%s"}
                                """.formatted(UUID.randomUUID(), UUID.randomUUID(), examiner)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aSpeakingReviewIsGradedOnExactlyTheFourSpeakingCriteria() throws Exception {
        String key = "practice/" + learner + "/first.wav";
        String examinerToken = "Bearer " + internalToken(examiner, "EXAMINER");
        String accepted = mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(speakingRequest(UUID.randomUUID(), key)))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        UUID reviewId = UUID.fromString(json.readTree(accepted).get("reviewSubmissionId").asText());
        UUID jobId = jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=?", UUID.class, reviewId);
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", jobId).header("Authorization", examinerToken))
                .andExpect(status().isOk());

        // Writing criteria, a missing criterion and a repeated one are all refused, and nothing is stored.
        for (String criteria : new String[] {"\"TA\",\"TR\",\"CC\",\"LR\"", "\"FC\",\"LR\",\"GRA\"", "\"FC\",\"FC\",\"GRA\",\"PR\""}) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", jobId).header("Authorization", examinerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(completeBody(criteria)))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE band IS NOT NULL"));
    }

    /** Opens a Speaking review (two recordings) and claims it; returns [reviewId, jobId]. */
    private UUID[] requestAndClaimSpeaking() throws Exception {
        String key = "practice/" + learner + "/first.wav";
        String accepted = mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(speakingRequest(UUID.randomUUID(), key)))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        UUID reviewId = UUID.fromString(json.readTree(accepted).get("reviewSubmissionId").asText());
        UUID jobId = jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=?", UUID.class, reviewId);
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", jobId)
                        .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER"))).andExpect(status().isOk());
        return new UUID[] {reviewId, jobId};
    }

    private static final String DETAIL_TEMPLATE = """
            {"notes":[{"recordingIndex":0,"atMs":4200,"category":"PRONUNCIATION","note":"Âm cuối bị nuốt.","suggestion":"Đọc rõ /d/ ở worked."}],
             "questions":[{"recordingIndex":1,"comment":"Trả lời ngắn.","modelAnswerAudio":"%s"}],
             "summary":{"strengths":"Tự tin.","fixFirst":["Mở rộng câu trả lời","Đọc rõ âm cuối"],"nextBand":"Thêm lý do và ví dụ cho mỗi câu."}}
            """;
    private static final String MODEL_FILE = "6f1c2b9e-3a4d-4e5f-8a7b-9c0d1e2f3a4b.webm";

    /** The examiner's own model-answer key, the only kind a review may carry. */
    private String ownDetail() {
        return DETAIL_TEMPLATE.formatted("model-answer/" + examiner + "/" + MODEL_FILE);
    }

    private String completeWithDetail(String detail) {
        return """
                {"band":6.5,"criteria":[
                   {"criterion":"FC","band":6.5,"comment":"Steady."},{"criterion":"LR","band":6.5,"comment":"Steady."},
                   {"criterion":"GRA","band":6.5,"comment":"Steady."},{"criterion":"PR","band":6.5,"comment":"Steady."}],
                 "errorCodes":[],"feedback":"Tốt.","speakingDetail":%s}
                """.formatted(detail);
    }

    @Test
    void theNotesQuestionCommentsAndSummaryAreStoredAndReadByTheLearner() throws Exception {
        UUID[] ids = requestAndClaimSpeaking();
        String examinerToken = "Bearer " + internalToken(examiner, "EXAMINER");

        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1]).header("Authorization", examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeWithDetail(ownDetail())))
                .andExpect(status().isNoContent());
        // The same grade again is a repeat, not a conflict.
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1]).header("Authorization", examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeWithDetail(ownDetail())))
                .andExpect(status().isNoContent());

        mvc.perform(get("/internal/assessments/human-reviews/{id}", ids[0])
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.speakingDetail.notes[0].atMs").value(4200))
                .andExpect(jsonPath("$.speakingDetail.notes[0].category").value("PRONUNCIATION"))
                .andExpect(jsonPath("$.speakingDetail.questions[0].modelAnswerAudio").value("model-answer/" + examiner + "/" + MODEL_FILE))
                .andExpect(jsonPath("$.speakingDetail.summary.fixFirst.length()").value(2));
    }

    @Test
    void aModelAnswerNeedsTheHeldJobAndIsPlayedBackToTheLearnerOnlyOnceTheReviewIsDone() throws Exception {
        UUID[] ids = requestAndClaimSpeaking();
        String examinerToken = "Bearer " + internalToken(examiner, "EXAMINER");
        String learnerToken = "Bearer " + internalToken(learner, "CUSTOMER");
        String key = "model-answer/" + examiner + "/" + MODEL_FILE;
        when(storage.put(any(), any(), any(), any())).thenReturn(new StoredObject("speaking-recordings", key, "audio/webm", 4L));
        when(storage.exists(any(), eq(key))).thenReturn(true);
        when(storage.signedDownloadUrl(any(), eq(key), any(Duration.class))).thenReturn("https://signed.example/model");
        MockMultipartFile audio = new MockMultipartFile("file", "take.webm", "audio/webm", new byte[] {0x1a, 0x45, (byte) 0xdf, (byte) 0xa3, 'w', 'e', 'b', 'm'});

        // Another examiner does not hold this job, so cannot add to it.
        mvc.perform(multipart("/api/assessments/grading-jobs/{id}/model-answers", ids[1]).file(audio)
                        .header("Authorization", "Bearer " + internalToken(UUID.randomUUID(), "EXAMINER")))
                .andExpect(status().isForbidden());

        mvc.perform(multipart("/api/assessments/grading-jobs/{id}/model-answers", ids[1]).file(audio).header("Authorization", examinerToken))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.mediaReference").value(key));
        assertEquals(1, count("SELECT count(*) FROM human_review_model_answers WHERE examiner_id=? AND object_key=?", examiner, key));
        mvc.perform(get("/api/assessments/grading-jobs/{id}/model-answer-url", ids[1]).param("key", key).header("Authorization", examinerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").value("https://signed.example/model"));

        // Nothing to hear while the review is not finished.
        mvc.perform(get("/internal/assessments/human-reviews/{id}/model-answers/1/url", ids[0]).header("Authorization", learnerToken))
                .andExpect(status().isNotFound());

        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1]).header("Authorization", examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeWithDetail(ownDetail())))
                .andExpect(status().isNoContent());

        mvc.perform(get("/internal/assessments/human-reviews/{id}/model-answers/1/url", ids[0]).header("Authorization", learnerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").value("https://signed.example/model"));
        // A question the examiner recorded nothing for, and another learner, get nothing.
        mvc.perform(get("/internal/assessments/human-reviews/{id}/model-answers/0/url", ids[0]).header("Authorization", learnerToken))
                .andExpect(status().isNotFound());
        mvc.perform(get("/internal/assessments/human-reviews/{id}/model-answers/1/url", ids[0])
                        .header("Authorization", "Bearer " + internalToken(UUID.randomUUID(), "CUSTOMER")))
                .andExpect(status().isNotFound());
    }

    @Test
    void aModelAnswerThatIsNotTheExaminersOwnUploadIsRefused() throws Exception {
        UUID[] ids = requestAndClaimSpeaking();
        String foreign = DETAIL_TEMPLATE.formatted("model-answer/" + UUID.randomUUID() + "/" + MODEL_FILE);
        String stolen = DETAIL_TEMPLATE.formatted("practice/" + learner + "/first.wav");
        for (String detail : new String[] {foreign, stolen}) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                            .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER"))
                            .contentType(MediaType.APPLICATION_JSON).content(completeWithDetail(detail)))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE band IS NOT NULL"));
    }

    @Test
    void aGradeWithoutDetailStillWorksAndAChangedDetailAfterCompletionIsAConflict() throws Exception {
        UUID[] ids = requestAndClaimSpeaking();
        String examinerToken = "Bearer " + internalToken(examiner, "EXAMINER");
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1]).header("Authorization", examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody("\"FC\",\"LR\",\"GRA\",\"PR\"")))
                .andExpect(status().isNoContent());

        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1]).header("Authorization", examinerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(completeWithDetail(ownDetail())))
                .andExpect(status().isConflict());
        mvc.perform(get("/internal/assessments/human-reviews/{id}", ids[0])
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER")))
                .andExpect(jsonPath("$.speakingDetail").doesNotExist());
    }

    @Test
    void aNoteOrCommentForAQuestionTheReviewDoesNotHaveIsRefused() throws Exception {
        UUID[] ids = requestAndClaimSpeaking();
        String detail = """
                {"notes":[{"recordingIndex":5,"atMs":100,"category":"GRAMMAR","note":"x"}]}""";

        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1])
                        .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER"))
                        .contentType(MediaType.APPLICATION_JSON).content(completeWithDetail(detail)))
                .andExpect(status().isBadRequest());
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE band IS NOT NULL"));
    }

    @Test
    void aNoteNeedsAKnownCategoryAndTextAndASummaryHasAtMostThreeThingsToFixFirst() throws Exception {
        UUID[] ids = requestAndClaimSpeaking();
        String examinerToken = "Bearer " + internalToken(examiner, "EXAMINER");
        for (String detail : new String[] {
                "{\"notes\":[{\"recordingIndex\":0,\"atMs\":1,\"category\":\"ACCENT\",\"note\":\"x\"}]}",
                "{\"notes\":[{\"recordingIndex\":0,\"atMs\":1,\"category\":\"GRAMMAR\",\"note\":\" \"}]}",
                "{\"summary\":{\"fixFirst\":[\"a\",\"b\",\"c\",\"d\"]}}"}) {
            mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", ids[1]).header("Authorization", examinerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(completeWithDetail(detail)))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE band IS NOT NULL"));
    }

    private String speakingRequest(UUID requestId, String objectKey) {
        return """
                {"requestId":"%s","sourceSubmissionId":"%s","source":"PRACTICE","skill":"SPEAKING",
                 "promptSnapshot":{"stem":"Part 1: Work and study"},
                 "rubric":{"code":"IELTS_SPEAKING","version":1,"criteria":[{"code":"FC"},{"code":"LR"},{"code":"GRA"},{"code":"PR"}]},
                 "recordings":[
                   {"partNo":1,"questionNo":1,"question":"Do you work or study?","objectKey":"%s","durationMs":12000},
                   {"partNo":1,"questionNo":2,"question":"Why did you choose it?","objectKey":"%s","durationMs":15000}],
                 "examinerId":"%s"}
                """.formatted(requestId, UUID.randomUUID(), objectKey, objectKey.replace("first", "second"), examiner);
    }

    private static String completeWithErrorCodes(String errorCodes) {
        return """
                {"band":6.5,"criteria":[
                   {"criterion":"FC","band":6.5,"comment":"Steady."},{"criterion":"LR","band":6.5,"comment":"Steady."},
                   {"criterion":"GRA","band":6.5,"comment":"Steady."},{"criterion":"PR","band":6.5,"comment":"Steady."}],
                 "errorCodes":[%s],"feedback":"Tốt."}
                """.formatted(errorCodes);
    }

    private static String completeBody(String criteriaCodes) {
        StringBuilder criteria = new StringBuilder();
        for (String code : criteriaCodes.split(",")) {
            if (criteria.length() > 0) criteria.append(',');
            criteria.append("{\"criterion\":").append(code).append(",\"band\":6.5,\"comment\":\"Steady.\"}");
        }
        return """
                {"band":6.5,"criteria":[%s],"errorCodes":[],"feedback":"Keep answers longer."}
                """.formatted(criteria);
    }
}
