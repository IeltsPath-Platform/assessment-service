package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.ExaminerDirectory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A Mentor review nobody grades: once the learner is told it is late, 48 hours of doing nothing close it. Exam attempts are
 * never closed that way. Handing the review to another examiner restarts the clock.
 */
class GradingExpiryIntegrationTest extends ExaminerIntegrationSupport {
    private static final String EXPIRY = "assessment.grading-expiry.v1";

    @MockitoBean com.ieltspath.assessment.infrastructure.client.AccessHumanGradingCreditClient credits;
    @Autowired ExpireUngradedReviewsUseCase expire;
    @Autowired AnnounceOverdueGradingUseCase announce;
    private final UUID second = UUID.randomUUID();

    @BeforeEach
    void freshJobs() {
        jdbc.update("DELETE FROM human_reviews");
        jdbc.update("DELETE FROM grading_jobs");
        jdbc.update("DELETE FROM human_review_submissions");
        jdbc.update("DELETE FROM outbox_events WHERE event_type IN ('" + EXPIRY + "','assessment.grading-overdue.v1')");
        for (UUID id : new UUID[]{examiner, second}) {
            when(examinerDirectory.find(id)).thenReturn(Optional.of(new ExaminerDirectory.Examiner(id, true, 30)));
        }
    }

    @Test
    void aReviewTheLearnerLeftAloneFor48HoursAfterTheLateNoticeIsClosedAndTheLearnerSeesItWasTheSystem() throws Exception {
        UUID job = requestReview(examiner);
        assertEquals(0, expire.cancel(Instant.now()), "not late yet, so no notice and nothing to close");

        chosenHoursAgo(job, 49);
        assertEquals(1, announce.execute(Instant.now()), "the learner is told it is late");
        assertEquals(0, expire.cancel(Instant.now()), "just told");

        noticedHoursAgo(job, 47);
        assertEquals(0, expire.cancel(Instant.now()), "still inside the 48 hours after the notice");

        noticedHoursAgo(job, 49);
        assertEquals(1, expire.cancel(Instant.now()));
        assertEquals(0, expire.cancel(Instant.now()), "already closed");

        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE id=? AND status='CANCELLED' AND auto_cancelled_at IS NOT NULL", job));
        var event = json.readTree(jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE event_type=?", String.class, EXPIRY));
        assertEquals(learner.toString(), event.get("learnerId").asText());
        assertEquals(job.toString(), event.get("gradingJobId").asText());
        UUID submission = jdbc.queryForObject("SELECT source_submission_id FROM human_review_submissions", UUID.class);
        assertEquals(submission.toString(), event.get("submissionId").asText(), "Access refunds the credit spent under this id");

        mvc.perform(get("/api/assessments/grading-jobs/mine").header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].state").value("CANCELLED"))
                .andExpect(jsonPath("$[0].autoCancelled").value(true)).andExpect(jsonPath("$[0].cancelAt").doesNotExist());
    }

    @Test
    void anOpenReviewTellsTheLearnerWhenItWillBeClosed() throws Exception {
        UUID job = requestReview(examiner);
        Instant chosenAt = jdbc.queryForObject("SELECT requested_at FROM grading_jobs WHERE id=?", java.sql.Timestamp.class, job).toInstant();
        String token = internalToken(learner, "CUSTOMER");

        // Before the late notice it is due 48 hours after the notice is due, that is 96 hours after the choice.
        String waiting = mvc.perform(get("/api/assessments/grading-jobs/mine").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].autoCancelled").value(false))
                .andReturn().getResponse().getContentAsString();
        assertEquals(chosenAt.plusSeconds(96 * 3600), Instant.parse(json.readTree(waiting).get(0).get("cancelAt").asText()));

        // Once the notice went out the clock is the notice: 48 hours after it.
        chosenHoursAgo(job, 50);
        assertEquals(1, announce.execute(Instant.now()));
        Instant noticedAt = jdbc.queryForObject("SELECT overdue_notified_at FROM grading_jobs WHERE id=?", java.sql.Timestamp.class, job).toInstant();
        String late = mvc.perform(get("/api/assessments/grading-jobs/mine").header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString();
        assertEquals(noticedAt.plusSeconds(48 * 3600), Instant.parse(json.readTree(late).get(0).get("cancelAt").asText()));
    }

    @Test
    void aReviewHandedToAnotherExaminerStartsAgain() throws Exception {
        UUID job = requestReview(examiner);
        chosenHoursAgo(job, 50);
        assertEquals(1, announce.execute(Instant.now()));
        noticedHoursAgo(job, 40);

        mvc.perform(post("/api/assessments/grading-jobs/{id}/examiner", job)
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"examinerId\":\"" + second + "\"}"))
                .andExpect(status().isOk());
        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE id=? AND overdue_notified_at IS NULL", job));

        assertEquals(0, expire.cancel(Instant.now().plusSeconds(60 * 3600)), "the new examiner has not been told it is late, let alone the learner");
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type=?", EXPIRY));
    }

    @Test
    void aLearnerWhoChoseToKeepWaitingIsNotClosedOnAndSeesNoCancelDate() throws Exception {
        UUID job = requestReview(examiner);
        String token = internalToken(learner, "CUSTOMER");
        keepWaiting(job, token).andExpect(status().isConflict());

        chosenHoursAgo(job, 50);
        assertEquals(1, announce.execute(Instant.now()));
        keepWaiting(job, token).andExpect(status().isOk()).andExpect(jsonPath("$.keptWaiting").value(true))
                .andExpect(jsonPath("$.cancelAt").doesNotExist());
        keepWaiting(job, token).andExpect(status().isOk());

        noticedHoursAgo(job, 200);
        assertEquals(0, expire.cancel(Instant.now()), "the learner answered, so nothing is closed for lack of one");
        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE id=? AND status='QUEUED'", job));
        mvc.perform(get("/api/assessments/grading-jobs/mine").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$[0].keptWaiting").value(true)).andExpect(jsonPath("$[0].state").value("OVERDUE"));
    }

    @Test
    void keepingWaitingIsOnlyForTheLearnersOwnOpenLateJobAndChangingTheExaminerClearsIt() throws Exception {
        UUID job = requestReview(examiner);
        chosenHoursAgo(job, 50);
        keepWaiting(job, internalToken(UUID.randomUUID(), "CUSTOMER")).andExpect(status().isNotFound());
        keepWaiting(job, internalToken(learner, "CUSTOMER")).andExpect(status().isOk());

        mvc.perform(post("/api/assessments/grading-jobs/{id}/examiner", job)
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"examinerId\":\"" + second + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.keptWaiting").value(false));

        jdbc.update("UPDATE grading_jobs SET status='CANCELLED' WHERE id=?", job);
        keepWaiting(job, internalToken(learner, "CUSTOMER")).andExpect(status().isConflict());
    }

    @Test
    void examAttemptsAndFinishedReviewsAreNeverClosed() throws Exception {
        UUID attemptJob = humanJob(courseEssay());
        UUID finished = requestReview(examiner);
        jdbc.update("UPDATE grading_jobs SET status='COMPLETED' WHERE id=?", finished);
        jdbc.update("UPDATE grading_jobs SET requested_at=CURRENT_TIMESTAMP-INTERVAL '30 days', overdue_notified_at=CURRENT_TIMESTAMP-INTERVAL '20 days' WHERE requested_examiner_id IS NOT NULL");

        assertEquals(0, expire.cancel(Instant.now()));
        assertEquals("QUEUED", jdbc.queryForObject("SELECT status FROM grading_jobs WHERE id=?", String.class, attemptJob));
        assertNull(jdbc.queryForObject("SELECT auto_cancelled_at FROM grading_jobs WHERE id=?", java.sql.Timestamp.class, finished));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type=?", EXPIRY));
    }

    private org.springframework.test.web.servlet.ResultActions keepWaiting(UUID job, String token) throws Exception {
        return mvc.perform(post("/api/assessments/grading-jobs/{id}/keep-waiting", job).header("Authorization", "Bearer " + token));
    }

    private void chosenHoursAgo(UUID job, int hours) {
        jdbc.update("UPDATE grading_jobs SET requested_at=CURRENT_TIMESTAMP-make_interval(hours => ?) WHERE id=?", hours, job);
    }

    private void noticedHoursAgo(UUID job, int hours) {
        jdbc.update("UPDATE grading_jobs SET overdue_notified_at=CURRENT_TIMESTAMP-make_interval(hours => ?) WHERE id=?", hours, job);
    }

    private UUID requestReview(UUID examinerId) throws Exception {
        String body = """
                {"requestId":"%s","sourceSubmissionId":"%s","source":"PRACTICE","task":"TASK_2",
                 "promptSnapshot":{"stem":"Discuss both views."},"essay":"An essay.",
                 "rubric":{"code":"IELTS_WRITING_TASK_2","version":1,"criteria":[]},"examinerId":"%s"}
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), examinerId);
        String answer = mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        UUID review = UUID.fromString(json.readTree(answer).get("reviewSubmissionId").asText());
        return jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=?", UUID.class, review);
    }
}
