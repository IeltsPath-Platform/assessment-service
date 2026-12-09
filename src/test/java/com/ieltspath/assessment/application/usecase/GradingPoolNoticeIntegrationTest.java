package com.ieltspath.assessment.application.usecase;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GradingPoolNoticeIntegrationTest extends ExaminerIntegrationSupport {
    private static final String TYPE = "assessment.grading-pool-waiting.v1";
    private static final Instant NOW = Instant.parse("2026-12-09T09:00:00Z");
    @Autowired AnnounceGradingPoolUseCase announce;

    @BeforeEach
    void clearPool() {
        jdbc.update("DELETE FROM human_reviews");
        jdbc.update("DELETE FROM grading_jobs");
        jdbc.update("DELETE FROM human_review_submissions");
        jdbc.update("DELETE FROM outbox_events");
    }

    @Test
    void newJobsProduceOneHourlyDigestAndLaterArrivalsWaitForNextHour() throws Exception {
        create(NOW.minusSeconds(49 * 3600));
        create(NOW);
        assertEquals(1, announce.execute(NOW));
        assertEquals(0, announce.execute(NOW.plusSeconds(10)));
        var first = event("hour:" + NOW);
        assertEquals(2, first.path("waitingCount").asInt());
        assertEquals(2, first.path("newCount").asInt());
        assertEquals(1, first.path("overdueCount").asInt());

        UUID late = create(NOW.plusSeconds(20));
        assertEquals(0, announce.execute(NOW.plusSeconds(30)));
        assertNull(jdbc.queryForObject("SELECT pool_notified_at FROM grading_jobs WHERE id=?", Timestamp.class, late));
        assertEquals(1, announce.execute(NOW.plusSeconds(3600)));
        assertEquals(1, event("hour:" + NOW.plusSeconds(3600)).path("newCount").asInt());
        assertEquals(2, count("SELECT count(*) FROM outbox_events WHERE event_type=?", TYPE));
    }

    @Test
    void overdueOnlyRemindersUseVietnamCalendarDays() throws Exception {
        UUID old = create(NOW.minusSeconds(49 * 3600));
        jdbc.update("UPDATE grading_jobs SET pool_notified_at=? WHERE id=?", Timestamp.from(NOW.minusSeconds(3600)), old);
        assertEquals(1, announce.execute(NOW));
        assertEquals(0, announce.execute(NOW.plusSeconds(3600)));
        assertEquals(0, announce.execute(Instant.parse("2026-12-09T16:59:59Z")));
        assertEquals(1, announce.execute(Instant.parse("2026-12-09T17:00:00Z")));
        assertEquals(0, event("day:2026-12-09").path("newCount").asInt());
        assertEquals(1, event("day:2026-12-10").path("overdueCount").asInt());
    }

    @Test
    void emptyFinishedAssignedPaidAndQaJobsDoNotTriggerMail() throws Exception {
        assertEquals(0, announce.execute(NOW));
        UUID completed = create(NOW);
        UUID cancelled = create(NOW);
        UUID paid = create(NOW);
        UUID qa = create(NOW);
        jdbc.update("UPDATE grading_jobs SET status='COMPLETED' WHERE id=?", completed);
        jdbc.update("UPDATE grading_jobs SET status='CANCELLED' WHERE id=?", cancelled);
        jdbc.update("UPDATE grading_jobs SET requested_examiner_id=?,requested_at=?,reason='HUMAN_CREDIT' WHERE id=?",
                examiner, Timestamp.from(NOW), paid);
        jdbc.update("UPDATE grading_jobs SET reason='QA_SAMPLE' WHERE id=?", qa);
        assertEquals(0, announce.execute(NOW));
        assertEquals(0, count("SELECT count(*) FROM grading_jobs WHERE pool_notified_at IS NOT NULL"));
    }

    @Test
    void notifiedRecentJobsDoNotTriggerAnotherMail() throws Exception {
        create(NOW);
        assertEquals(1, announce.execute(NOW));
        assertEquals(0, announce.execute(NOW.plusSeconds(3600)));
    }

    @Test
    void concurrentInstancesProduceOneDigestEvenWithOverdueJobs() throws Exception {
        create(NOW.minusSeconds(49 * 3600));
        CountDownLatch ready = new CountDownLatch(2), go = new CountDownLatch(1);
        try (var threads = Executors.newFixedThreadPool(2)) {
            var first = threads.submit(() -> runTogether(ready, go));
            var second = threads.submit(() -> runTogether(ready, go));
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            assertEquals(1, first.get(20, TimeUnit.SECONDS) + second.get(20, TimeUnit.SECONDS));
        }
        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE event_type=?", TYPE));
    }

    @Test
    void rollingBackDigestAlsoRestoresUnnotifiedJobs() throws Exception {
        create(NOW);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertEquals(1, announce.execute(NOW));
            tx.setRollbackOnly();
        });
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type=?", TYPE));
        assertEquals(0, count("SELECT count(*) FROM grading_jobs WHERE pool_notified_at IS NOT NULL"));
        assertEquals(1, announce.execute(NOW));
    }

    private int runTogether(CountDownLatch ready, CountDownLatch go) throws Exception {
        ready.countDown();
        assertTrue(go.await(10, TimeUnit.SECONDS));
        return announce.execute(NOW);
    }

    private com.fasterxml.jackson.databind.JsonNode event(String period) throws Exception {
        return json.readTree(jdbc.queryForObject("SELECT payload::text FROM outbox_events WHERE event_type=? AND payload->>'periodKey'=?",
                String.class, TYPE, period));
    }

    private UUID create(Instant at) throws Exception {
        var request = json.createObjectNode();
        request.put("requestId", UUID.randomUUID().toString()).put("sourceSubmissionId", UUID.randomUUID().toString())
                .put("source", "PRACTICE").put("task", "TASK_2").put("essay", "An independent essay.")
                .put("systemReason", "LLM_FAILED");
        request.putObject("promptSnapshot").put("stem", "Discuss transport.");
        request.putObject("rubric").put("code", "IELTS_WRITING").put("version", 1).putArray("criteria");
        var reply = mvc.perform(post("/internal/assessments/human-reviews")
                        .header("Authorization", "Bearer " + internalToken(learner, "CUSTOMER"))
                        .contentType(MediaType.APPLICATION_JSON).content(request.toString()))
                .andExpect(status().isAccepted()).andReturn().getResponse();
        UUID review = UUID.fromString(json.readTree(reply.getContentAsString()).get("reviewSubmissionId").asText());
        UUID job = jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=?", UUID.class, review);
        jdbc.update("UPDATE grading_jobs SET created_at=? WHERE id=?", Timestamp.from(at), job);
        return job;
    }
}
