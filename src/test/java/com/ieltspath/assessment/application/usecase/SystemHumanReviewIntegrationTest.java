package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ieltspath.assessment.application.port.DueSoonNoticeStore;
import com.ieltspath.assessment.application.port.GradingExpiryStore;
import com.ieltspath.assessment.application.port.OverdueNoticeStore;
import com.ieltspath.assessment.application.port.SpeakingRecordingStore;
import com.ieltspath.assessment.infrastructure.persistence.adapter.JdbcDeletedUserStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SystemHumanReviewIntegrationTest extends ExaminerIntegrationSupport {
    @Autowired DueSoonNoticeStore dueSoon;
    @Autowired OverdueNoticeStore overdue;
    @Autowired GradingExpiryStore expiry;
    @Autowired ExpireUngradedReviewsUseCase expire;
    @Autowired SpeakingRecordingStore recordings;
    @Autowired JdbcDeletedUserStore deletedUsers;
    @Autowired com.ieltspath.assessment.application.port.HumanReviewStore humanReviews;
    @org.springframework.test.context.bean.override.mockito.MockitoBean com.ieltspath.commonstorage.ObjectStorage storage;

    private final UUID other = UUID.randomUUID();

    @BeforeEach
    void clearReviews() {
        jdbc.update("DELETE FROM human_reviews");
        jdbc.update("DELETE FROM grading_jobs");
        jdbc.update("DELETE FROM human_review_submissions");
        jdbc.update("DELETE FROM outbox_events");
    }

    @Test
    void systemRequestIsIdempotentAndNeedsExactlyOneAssignmentMode() throws Exception {
        ObjectNode request = request();
        UUID review = create(request);
        assertEquals(review, create(request));
        assertEquals(1, count("SELECT count(*) FROM human_review_submissions"));
        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE reason='LLM_FAILED' AND requested_examiner_id IS NULL AND requested_at IS NULL"));
        assertEquals(0, count("SELECT count(*) FROM outbox_events"));
        verifyNoInteractions(examinerDirectory);

        request.put("requestId", UUID.randomUUID().toString());
        request.put("sourceSubmissionId", UUID.randomUUID().toString());
        request.put("examinerId", examiner.toString());
        send(request).andExpect(status().isBadRequest());
        request.remove(List.of("examinerId", "systemReason"));
        send(request).andExpect(status().isBadRequest());
        request.put("systemReason", "COURSE_GATE_POLICY");
        send(request).andExpect(status().isBadRequest());
    }

    @Test
    void bothExaminersSeeThePoolButNotAnotherExaminersPaidJob() throws Exception {
        UUID job = job(create(request()));
        UUID paid = job(create(request()));
        jdbc.update("UPDATE grading_jobs SET reason='HUMAN_CREDIT',requested_examiner_id=?,requested_at=CURRENT_TIMESTAMP WHERE id=?", other, paid);
        queue(examiner).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(job.toString()))
                .andExpect(jsonPath("$.content[0].systemSent").value(true));
        queue(other).andExpect(jsonPath("$.totalElements").value(2));
        claim(job, examiner).andExpect(status().isOk());
        queue(other).andExpect(jsonPath("$.totalElements").value(1));
        queue(examiner).andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/assessments/grading-jobs/{id}/essay", job).header("Authorization", bearer(examiner)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/assessments/grading-jobs/{id}/essay", job).header("Authorization", bearer(other)))
                .andExpect(status().isForbidden());
        claim(paid, examiner).andExpect(status().isConflict());
        claim(job, other).andExpect(status().isConflict());
    }

    @Test
    void learnerJobKeepsItsPoolIdentityWhenAnExaminerClaimsIt() throws Exception {
        UUID job = job(create(request()));
        mvc.perform(get("/api/assessments/grading-jobs/mine").header("Authorization", learnerBearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].systemSent").value(true))
                .andExpect(jsonPath("$[0].claimedAt").doesNotExist());
        claim(job, examiner).andExpect(status().isOk());
        mvc.perform(get("/api/assessments/grading-jobs/mine").header("Authorization", learnerBearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].systemSent").value(true))
                .andExpect(jsonPath("$[0].claimedAt").isNotEmpty())
                .andExpect(jsonPath("$[0].canChoose").value(false));
    }

    @Test
    void concurrentClaimsHaveExactlyOneWinner() throws Exception {
        UUID job = job(create(request()));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> concurrentClaim(job, examiner, ready, go));
            var second = workers.submit(() -> concurrentClaim(job, other, ready, go));
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            assertEquals(List.of(200, 409), List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS))
                    .stream().sorted().toList());
        }
        assertEquals(1, count("SELECT count(*) FROM human_reviews WHERE grading_job_id=? AND status='ASSIGNED'", job));
    }

    @Test
    void expiredClaimCanBeTakenOverAndTheOldExaminerLosesDraftAndCompletionRights() throws Exception {
        UUID review = create(request());
        UUID job = job(review);
        claim(job, examiner).andExpect(status().isOk());
        saveDraft(job, examiner).andExpect(status().isNoContent());
        saveDraft(job, other).andExpect(status().isForbidden());
        complete(job, other).andExpect(status().isForbidden());
        jdbc.update("UPDATE grading_jobs SET claimed_at=CURRENT_TIMESTAMP-INTERVAL '49 hours' WHERE id=?", job);
        queue(other).andExpect(jsonPath("$.totalElements").value(1));
        claim(job, other).andExpect(status().isOk());
        mvc.perform(get("/api/assessments/grading-jobs/{id}/human-review/draft", job).header("Authorization", bearer(other)))
                .andExpect(status().isNoContent());
        saveDraft(job, examiner).andExpect(status().isForbidden());
        complete(job, examiner).andExpect(status().isForbidden());
        complete(job, other).andExpect(status().isNoContent());
        complete(job, other).andExpect(status().isNoContent());
        complete(job, examiner).andExpect(status().isForbidden());
        mvc.perform(get("/internal/assessments/human-reviews/{id}", review).header("Authorization", learnerBearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.examinerId").value(other.toString()))
                .andExpect(jsonPath("$.systemSent").value(true));
        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.grading-completed.v1'"));
        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE id=? AND requested_examiner_id IS NULL AND requested_at IS NULL", job));
    }

    @Test
    void learnerCanCancelButCannotChooseOrKeepWaitingForAPracticePoolReview() throws Exception {
        UUID review = create(request());
        UUID job = job(review);
        mvc.perform(get("/api/assessments/grading-jobs/mine").header("Authorization", learnerBearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].state").value("IN_POOL"))
                .andExpect(jsonPath("$[0].canChoose").value(false)).andExpect(jsonPath("$[0].canCancel").value(true))
                .andExpect(jsonPath("$[0].deadline").doesNotExist()).andExpect(jsonPath("$[0].cancelAt").exists());
        mvc.perform(post("/api/assessments/grading-jobs/{id}/examiner", job).header("Authorization", learnerBearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"examinerId\":\"" + examiner + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(poolMessage()));
        mvc.perform(post("/api/assessments/grading-jobs/{id}/keep-waiting", job).header("Authorization", learnerBearer()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(poolMessage()));
        mvc.perform(post("/internal/assessments/human-reviews/{id}/cancel", review).header("Authorization", learnerBearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void overduePoolReviewClosesOnceAndDropsTheClaimedDraft() throws Exception {
        UUID review = create(request());
        UUID job = job(review);
        claim(job, examiner).andExpect(status().isOk());
        saveDraft(job, examiner).andExpect(status().isNoContent());
        jdbc.update("UPDATE grading_jobs SET created_at=CURRENT_TIMESTAMP-INTERVAL '95 hours' WHERE id=?", job);
        assertEquals(0, expire.cancel(Instant.now()));
        jdbc.update("UPDATE grading_jobs SET created_at=CURRENT_TIMESTAMP-INTERVAL '97 hours' WHERE id=?", job);
        assertEquals(1, expire.cancel(Instant.now()));
        assertEquals(0, expire.cancel(Instant.now()));
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM grading_jobs WHERE id=?", String.class, job));
        assertEquals(0, count("SELECT count(*) FROM human_reviews WHERE grading_job_id=? AND draft_payload IS NOT NULL", job));
        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.grading-expiry.v1'"));
        var event = json.readTree(jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE event_type='assessment.grading-expiry.v1'", String.class));
        assertTrue(event.path("examinerId").isNull() || event.path("examinerId").isMissingNode());
        assertEquals(review.toString(), event.path("gradingJobId").asText());
        complete(job, examiner).andExpect(status().isConflict());
    }

    @Test
    void poolExpirySkipsTestMockQaAndLegacyAttemptJobs() throws Exception {
        for (String source : List.of("TEST", "MOCK")) {
            UUID review = create(request());
            jdbc.update("UPDATE human_review_submissions SET source=? WHERE id=?", source, review);
            mvc.perform(post("/internal/assessments/human-reviews/{id}/cancel", review).header("Authorization", learnerBearer()))
                    .andExpect(status().isBadRequest());
        }
        UUID qa = job(create(request()));
        jdbc.update("UPDATE grading_jobs SET reason='QA_SAMPLE' WHERE id=?", qa);
        humanJob(courseEssay());
        jdbc.update("UPDATE grading_jobs SET created_at=CURRENT_TIMESTAMP-INTERVAL '10 days'");
        assertEquals(0, expire.cancel(Instant.now()));
        assertEquals(0, count("SELECT count(*) FROM grading_jobs WHERE status='CANCELLED'"));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.grading-expiry.v1'"));
    }

    @Test
    void twoExpiryWorkersCloseEachPoolReviewOnce() throws Exception {
        for (int i = 0; i < 4; i++) create(request());
        jdbc.update("UPDATE grading_jobs SET created_at=CURRENT_TIMESTAMP-INTERVAL '97 hours'");
        CountDownLatch go = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> { go.await(); return expire.cancel(Instant.now()); });
            var second = workers.submit(() -> { go.await(); return expire.cancel(Instant.now()); });
            go.countDown();
            assertEquals(4, first.get(20, TimeUnit.SECONDS) + second.get(20, TimeUnit.SECONDS));
        }
        assertEquals(4, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.grading-expiry.v1'"));
    }

    @Test
    void cancellingPoolReviewIsOwnedIdempotentAndAllowsANewRequestForTheSameAnswer() throws Exception {
        ObjectNode request = request();
        UUID review = create(request);
        UUID job = job(review);
        mvc.perform(post("/internal/assessments/human-reviews/{id}/cancel", review)
                        .header("Authorization", "Bearer " + internalToken(other, "CUSTOMER")))
                .andExpect(status().isNotFound());
        claim(job, examiner).andExpect(status().isOk());
        saveDraft(job, examiner).andExpect(status().isNoContent());
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/internal/assessments/human-reviews/{id}/cancel", review).header("Authorization", learnerBearer()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        }
        assertEquals(0, count("SELECT count(*) FROM human_reviews WHERE grading_job_id=? AND draft_payload IS NOT NULL", job));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.grading-expiry.v1'"));
        assertEquals(review, create(request));
        request.put("requestId", UUID.randomUUID().toString());
        UUID next = create(request);
        assertNotEquals(review, next);
        assertEquals(next, create(request));
        claim(job(next), examiner).andExpect(status().isOk());
        complete(job(next), examiner).andExpect(status().isNoContent());
        mvc.perform(post("/internal/assessments/human-reviews/{id}/cancel", next).header("Authorization", learnerBearer()))
                .andExpect(status().isConflict());
        request.put("requestId", UUID.randomUUID().toString());
        send(request).andExpect(status().isConflict());
    }

    @Test
    void aClosedPoolReviewAllowsAChosenTeacherForTheSameAnswer() throws Exception {
        org.mockito.Mockito.when(examinerDirectory.find(examiner)).thenReturn(java.util.Optional.of(
                new com.ieltspath.assessment.application.port.ExaminerDirectory.Examiner(examiner, true, 10)));
        ObjectNode request = request();
        UUID closed = create(request);
        mvc.perform(post("/internal/assessments/human-reviews/{id}/cancel", closed).header("Authorization", learnerBearer()))
                .andExpect(status().isOk());
        request.put("requestId", UUID.randomUUID().toString()).put("examinerId", examiner.toString());
        request.remove("systemReason");

        UUID chosen = create(request);

        assertNotEquals(closed, chosen);
        assertEquals(chosen, create(request));
        assertEquals(1, count("SELECT count(*) FROM human_review_submissions WHERE source_submission_id=? AND NOT fallback_closed",
                UUID.fromString(request.path("sourceSubmissionId").asText())));
        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE human_review_submission_id=? AND requested_examiner_id=? AND reason='HUMAN_CREDIT'", chosen, examiner));
        request.put("requestId", UUID.randomUUID().toString());
        send(request).andExpect(status().isConflict());
    }

    @Test
    void anOpenPoolReviewStillBlocksAChosenTeacherForTheSameAnswer() throws Exception {
        org.mockito.Mockito.when(examinerDirectory.find(examiner)).thenReturn(java.util.Optional.of(
                new com.ieltspath.assessment.application.port.ExaminerDirectory.Examiner(examiner, true, 10)));
        ObjectNode request = request();
        create(request);
        request.put("requestId", UUID.randomUUID().toString()).put("examinerId", examiner.toString());
        request.remove("systemReason");
        send(request).andExpect(status().isConflict());
        assertEquals(1, count("SELECT count(*) FROM human_review_submissions"));
    }

    @Test
    void reminderAndExpiryJobsIgnoreThePoolAndDashboardCountsItsHolder() throws Exception {
        UUID job = job(create(request()));
        jdbc.update("UPDATE grading_jobs SET created_at=CURRENT_TIMESTAMP-INTERVAL '10 days' WHERE id=?", job);
        claim(job, examiner).andExpect(status().isOk());
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            Instant now = Instant.now();
            assertTrue(dueSoon.claimUnreminded(now, now.minusSeconds(20 * 86400), 100).isEmpty());
            assertTrue(overdue.claimUnannounced(now, 100).isEmpty());
            assertTrue(expiry.claimToCancel(now, 100).isEmpty());
        });
        mvc.perform(get("/api/assessments/examiners/me/summary").header("Authorization", bearer(examiner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.queued").value(1))
                .andExpect(jsonPath("$.overdue").value(1)).andExpect(jsonPath("$.receivedToday").value(0));
    }

    @Test
    void deletingTheHolderReturnsTheJobToThePool() throws Exception {
        UUID job = job(create(request()));
        claim(job, examiner).andExpect(status().isOk());
        saveDraft(job, examiner).andExpect(status().isNoContent());
        new TransactionTemplate(transactions).executeWithoutResult(tx -> deletedUsers.deleteUserAssessmentData(examiner));
        queue(other).andExpect(jsonPath("$.totalElements").value(1));
        claim(job, other).andExpect(status().isOk());
        assertEquals(0, count("SELECT count(*) FROM human_reviews WHERE grading_job_id=? AND draft_payload IS NOT NULL", job));
    }

    @Test
    void examRecordingIsOwnedPrivateAndRetainedUntilTheReviewFinishes() throws Exception {
        String key = "speaking/" + learner + "/" + UUID.randomUUID() + ".wav";
        org.mockito.Mockito.when(storage.exists(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(key)))
                .thenReturn(true);
        org.mockito.Mockito.when(storage.signedDownloadUrl(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(key), org.mockito.ArgumentMatchers.any(java.time.Duration.class)))
                .thenReturn("https://signed.example/exam-recording");
        UUID submission = submissions.execute(new com.ieltspath.assessment.application.command.CreateLearnerSubmissionCommand(
                learner, null, "{}", com.ieltspath.assessment.domain.vo.Skill.SPEAKING, null, key,
                "recording-" + UUID.randomUUID())).id();
        jdbc.update("UPDATE learner_submissions SET submitted_at=CURRENT_TIMESTAMP-INTERVAL '100 days' WHERE id=?", submission);
        ObjectNode request = request();
        request.remove(List.of("essay", "task"));
        request.put("source", "TEST").put("skill", "SPEAKING");
        var recording = request.putArray("recordings").addObject().put("partNo", 1).put("questionNo", 1)
                .put("question", "Describe your home.").put("durationMs", 10000)
                .put("objectKey", "speaking/" + other + "/stolen.wav");
        send(request).andExpect(status().isBadRequest());
        recording.put("objectKey", key);
        UUID job = job(create(request));
        claim(job, examiner).andExpect(status().isOk());
        assertEquals(key, humanReviews.recordingFor(job, examiner, 0).orElseThrow().objectKey());
        assertTrue(humanReviews.recordingFor(job, other, 0).isEmpty());
        mvc.perform(get("/api/assessments/grading-jobs/{id}/recordings/0/url", job)
                        .header("Authorization", bearer(examiner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").value("https://signed.example/exam-recording"));
        mvc.perform(get("/api/assessments/grading-jobs/{id}/recordings/0/url", job)
                        .header("Authorization", bearer(other)))
                .andExpect(status().isForbidden());
        assertTrue(recordings.findExpired(Instant.now().minusSeconds(90L * 86400), 100).stream()
                .noneMatch(row -> row.id().equals(submission)));
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", job).header("Authorization", bearer(examiner))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"band":6.5,"criteria":[{"criterion":"FC","band":6.5,"comment":"Rõ."},
                                  {"criterion":"LR","band":6.5,"comment":"Rõ."},{"criterion":"GRA","band":6.5,"comment":"Rõ."},
                                  {"criterion":"PR","band":6.5,"comment":"Rõ."}],"feedback":"Nói rõ ràng.","errorCodes":[]}
                                """))
                .andExpect(status().isNoContent());
        assertTrue(recordings.findExpired(Instant.now().minusSeconds(90L * 86400), 100).stream()
                .anyMatch(row -> row.id().equals(submission)));
    }

    private int concurrentClaim(UUID job, UUID who, CountDownLatch ready, CountDownLatch go) throws Exception {
        ready.countDown();
        assertTrue(go.await(10, TimeUnit.SECONDS));
        var response = claim(job, who).andReturn().getResponse();
        if (response.getStatus() == 409) assertFalse(json.readTree(response.getContentAsString()).path("message").asText().isBlank());
        return response.getStatus();
    }

    private ObjectNode request() {
        ObjectNode request = json.createObjectNode();
        request.put("requestId", UUID.randomUUID().toString()).put("sourceSubmissionId", UUID.randomUUID().toString())
                .put("source", "PRACTICE").put("task", "TASK_2").put("essay", "My independent essay.")
                .put("systemReason", "LLM_FAILED");
        request.putObject("promptSnapshot").put("stem", "Discuss transport.");
        request.putObject("rubric").put("code", "IELTS_WRITING").put("version", 1).putArray("criteria");
        return request;
    }

    private UUID create(ObjectNode request) throws Exception {
        var response = send(request).andExpect(status().isAccepted()).andReturn().getResponse();
        return UUID.fromString(json.readTree(response.getContentAsString()).get("reviewSubmissionId").asText());
    }

    private ResultActions send(ObjectNode request) throws Exception {
        return mvc.perform(post("/internal/assessments/human-reviews").header("Authorization", learnerBearer())
                .contentType(MediaType.APPLICATION_JSON).content(request.toString()));
    }

    private UUID job(UUID review) {
        return jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=?", UUID.class, review);
    }

    private ResultActions queue(UUID who) throws Exception {
        return mvc.perform(get("/api/assessments/grading-jobs").param("mode", "HUMAN").param("status", "QUEUED")
                .header("Authorization", bearer(who))).andExpect(status().isOk());
    }

    private ResultActions claim(UUID job, UUID who) throws Exception {
        return mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", job).header("Authorization", bearer(who)));
    }

    private ResultActions saveDraft(UUID job, UUID who) throws Exception {
        return mvc.perform(put("/api/assessments/grading-jobs/{id}/human-review/draft", job).header("Authorization", bearer(who))
                .contentType(MediaType.APPLICATION_JSON).content("{\"band\":6.0,\"feedback\":\"Nhận xét đang viết.\"}"));
    }

    private ResultActions complete(UUID job, UUID who) throws Exception {
        return mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", job).header("Authorization", bearer(who))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"band":6.5,"criteria":[{"criterion":"taskResponse","band":6.5,"comment":"Rõ."},
                         {"criterion":"coherence","band":6.5,"comment":"Rõ."},
                         {"criterion":"lexical","band":6.5,"comment":"Rõ."},
                         {"criterion":"grammar","band":6.5,"comment":"Rõ."}],
                         "feedback":"Bài viết rõ ràng.","errorCodes":[]}
                        """));
    }

    private String bearer(UUID who) throws Exception { return "Bearer " + internalToken(who, "EXAMINER"); }
    private String learnerBearer() throws Exception { return "Bearer " + internalToken(learner, "CUSTOMER"); }
    private static String poolMessage() { return "Bài này do hệ thống gửi cho giáo viên, bạn không cần chọn giáo viên."; }
}
