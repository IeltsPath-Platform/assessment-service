package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.ieltspath.assessment.application.command.*;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.service.HumanReviewService;
import com.ieltspath.assessment.domain.vo.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties = "assessment.qa.sample-rate=1")
class TestExaminerFallbackIntegrationTest extends ExaminerIntegrationSupport {
    @Autowired SaveAttemptResponseUseCase answers;
    @Autowired HumanReviewService reviews;
    @Autowired com.ieltspath.assessment.application.service.TestExaminerRecovery recovery;

    @ParameterizedTest @ValueSource(strings = {"TOPIC_TEST", "PRACTICE_TEST"})
    void failedEssayCreatesSharedReviewAndPartialResultWithoutScoringThePendingItem(String type) throws Exception {
        Gate gate = gate(type, 1, true, true);
        learningFails(gate.attempt(), "NOT_CONFIGURED");
        assertEquals(1, reviewJobs(gate.attempt()).size());
        assertEquals(0, count("SELECT count(*) FROM grading_jobs j JOIN learner_submissions l ON l.id=j.submission_id "
                + "WHERE l.attempt_item_id=? AND j.grading_mode='HUMAN'", gate.essays().getFirst()));
        JsonNode initial = event(gate.attempt(), 1);
        assertTrue(initial.path("data").path("partial").asBoolean());
        assertEquals(1, initial.path("data").path("item_results").size());
        assertEquals(1, count("SELECT count(*) FROM human_review_submissions WHERE source='TEST' AND learner_id=?", learner));
        assertEquals("LLM_NOT_CONFIGURED", jdbc.queryForObject("SELECT reason FROM grading_jobs WHERE id=?",
                String.class, reviewJobs(gate.attempt()).getFirst()));
        mvc.perform(get("/api/assessments/attempts/{id}/result", gate.attempt()).with(user(learner.toString()).roles("CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.awaitingExaminer").value(true))
                .andExpect(jsonPath("$.items[0].examinerReview.status").value("PENDING"));
        if (type.equals("TOPIC_TEST")) {
            mvc.perform(get("/api/assessments/attempts/{id}/result", gate.attempt()).with(user(learner.toString()).roles("CUSTOMER")))
                    .andExpect(jsonPath("$.solutions").doesNotExist());
        }
        assertEquals(0, count("SELECT count(*) FROM skill_scores s JOIN assessment_results r ON r.id=s.result_id WHERE r.attempt_id=?", gate.attempt()));
    }

    @Test void essayOnlyPartialHasAnEmptyValidEventAndCanBeRead() throws Exception {
        Gate gate = gate("TOPIC_TEST", 1, false, true);
        learningFails(gate.attempt(), "GRADING_FAILED");
        assertTrue(event(gate.attempt(), 1).path("data").path("item_results").isEmpty());
        mvc.perform(get("/api/assessments/attempts/{id}/result", gate.attempt()).with(user(learner.toString()).roles("CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.awaitingExaminer").value(true))
                .andExpect(jsonPath("$.items[0].correct").isEmpty());
    }

    @Test void twoEssaysWaitForAllReviewsAndKeepTheOriginalCompletionTime() throws Exception {
        Gate gate = gate("TOPIC_TEST", 2, false, true);
        learningFails(gate.attempt(), "DAILY_LIMIT_REACHED");
        List<UUID> jobs = reviewJobs(gate.attempt());
        String completed = event(gate.attempt(), 1).path("data").path("completed_at").asText();
        finish(jobs.get(0), new BigDecimal("6.0"));
        assertEquals(1, events(gate.attempt()));
        finish(jobs.get(1), new BigDecimal("5.0"));
        finish(jobs.get(1), new BigDecimal("5.0"));
        assertEquals(2, events(gate.attempt()));
        JsonNode finalEvent = event(gate.attempt(), 2).path("data");
        assertFalse(finalEvent.path("partial").asBoolean());
        assertEquals(2, finalEvent.path("item_results").size());
        assertEquals(completed, finalEvent.path("completed_at").asText());
        assertEquals(2, count("SELECT count(*) FROM essay_grade_comparisons WHERE examiner_id=?", examiner));
        assertEquals(2, count("SELECT count(*) FROM grading_jobs WHERE reason='QA_SAMPLE' AND user_id=?", learner));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.human-review-completed.v1' AND payload::text LIKE ?", "%" + learner + "%"));
        assertEquals(0, count("SELECT count(*) FROM error_analysis_items e JOIN item_results i ON i.id=e.item_result_id JOIN assessment_results r ON r.id=i.result_id WHERE r.attempt_id=?", gate.attempt()));
        mvc.perform(get("/api/assessments/attempts/{id}/result", gate.attempt()).with(user(learner.toString()).roles("CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.awaitingExaminer").value(false))
                .andExpect(jsonPath("$.percent").value(50.0))
                .andExpect(jsonPath("$.items[0].examinerReview.status").value("DONE"))
                .andExpect(jsonPath("$.items[0].examinerReview.feedback").value("Nhận xét của giáo viên."));
    }

    @Test void concurrentReviewCompletionCreatesOnlyOneFinalVersion() throws Exception {
        Gate gate = gate("TOPIC_TEST", 2, false, true);
        learningFails(gate.attempt(), "NOT_CONFIGURED");
        List<UUID> jobs = reviewJobs(gate.attempt());
        for (UUID job : jobs) claim(job);
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var work = jobs.stream().map(job -> pool.submit(() -> {
                ready.countDown();
                try { assertTrue(go.await(10, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new RuntimeException(e); }
                reviews.complete(job, examiner, command(new BigDecimal("6.5")));
            })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            for (Future<?> future : work) future.get(20, TimeUnit.SECONDS);
        }
        assertEquals(2, events(gate.attempt()));
        assertEquals(1, count("SELECT count(*) FROM assessment_results WHERE attempt_id=? AND result_version=2", gate.attempt()));
    }

    @Test void courseWaitsForTeacherBlocksDuplicateAndAllowsNewAttemptAfterCompletion() throws Exception {
        Gate gate = gate("COURSE_TEST", 1, false, true);
        mvc.perform(get("/api/assessments/attempts/{id}/result", gate.attempt()).with(user(learner.toString()).roles("CUSTOMER")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.details.code").value("RESULT_PENDING_EXAMINER"));
        String startBody = json.writeValueAsString(Map.of("packageVersionId", gate.version(), "mode", "STANDARD", "channel", "WEB"));
        mvc.perform(post("/api/assessments/attempts").with(user(learner.toString()).roles("CUSTOMER"))
                        .contentType("application/json").content(startBody))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.details.code").value("COURSE_TEST_PENDING"));
        learningFails(gate.attempt(), "NOT_CONFIGURED");
        assertEquals(0, events(gate.attempt()));
        finish(reviewJobs(gate.attempt()).getFirst(), new BigDecimal("6.5"));
        assertEquals(1, events(gate.attempt()));
        assertFalse(event(gate.attempt(), 1).path("data").path("partial").asBoolean());
        assertNotNull(start.execute(new StartAssessmentAttemptCommand(learner, gate.version(), AttemptMode.STANDARD, AttemptChannel.WEB)).id());
    }

    @Test void blankCourseEssayScoresZeroWithoutAnyReview() throws Exception {
        Gate gate = gate("COURSE_TEST", 1, false, false);
        assertEquals(1, events(gate.attempt()));
        assertTrue(reviewJobs(gate.attempt()).isEmpty());
        assertEquals(0.0, event(gate.attempt(), 1).path("data").path("item_results").get(0).path("score").asDouble());
    }

    @Test void repeatedLearningFailureCreatesOneReviewAndOnePartialVersion() {
        Gate gate = gate("TOPIC_TEST", 1, false, true);
        UUID message = UUID.randomUUID();
        var data = new com.ieltspath.events.assessment.EssayGradingCompletedV1.Data(gate.attempt(), learner, List.of(
                new com.ieltspath.events.assessment.EssayGradingCompletedV1.Item(gate.essays().getFirst(), "FAILED", null,
                        null, List.of(), List.of(), null, "GRADING_FAILED")));
        learningResults.apply(message, data);
        learningResults.apply(message, data);
        learningResults.apply(UUID.randomUUID(), data);
        assertEquals(1, reviewJobs(gate.attempt()).size());
        assertEquals(1, events(gate.attempt()));
    }

    @Test void courseReviewKeepsFrozenSubmissionAndLatePreviewCannotReplaceTeacherScore() throws Exception {
        Gate gate = gate("COURSE_TEST", 1, false, true);
        UUID source = jdbc.queryForObject("SELECT submission_id FROM grading_jobs WHERE grading_mode='AI' AND submission_id IN (SELECT id FROM learner_submissions WHERE attempt_item_id=?)", UUID.class, gate.essays().getFirst());
        submissions.execute(new CreateLearnerSubmissionCommand(learner, gate.essays().getFirst(), "{}", Skill.WRITING,
                "Another essay submitted later.", null, "later-" + gate.attempt()));
        assertEquals(source, jdbc.queryForObject("SELECT h.source_submission_id FROM human_review_submissions h JOIN test_examiner_reviews t ON t.review_submission_id=h.id WHERE t.attempt_id=?", UUID.class, gate.attempt()));
        finish(reviewJobs(gate.attempt()).getFirst(), new BigDecimal("5.0"));
        learningGrades(gate.attempt(), new BigDecimal("8.0"), "Bản xem trước.", List.of(), List.of());
        assertEquals(1, events(gate.attempt()));
        assertEquals(0.0, event(gate.attempt(), 1).path("data").path("item_results").get(0).path("score").asDouble());
        assertEquals(new BigDecimal("5.0"), jdbc.queryForObject("SELECT examiner_band FROM essay_grade_comparisons WHERE submission_id=?", BigDecimal.class, source));
        assertEquals(new BigDecimal("8.0"), jdbc.queryForObject("SELECT llm_band FROM essay_grade_comparisons WHERE submission_id=?", BigDecimal.class, source));
    }

    @Test void pendingResultsStillRequireOwnershipAndPracticeKeepsSolutions() throws Exception {
        Gate gate = gate("PRACTICE_TEST", 1, true, true);
        learningFails(gate.attempt(), "NOT_CONFIGURED");
        mvc.perform(get("/api/assessments/attempts/{id}/result", gate.attempt()).with(user(UUID.randomUUID().toString()).roles("CUSTOMER")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.details.code").doesNotExist());
        mvc.perform(get("/api/assessments/attempts/{id}/result", gate.attempt()).with(user(learner.toString()).roles("CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.solutions").isArray());
    }

    @Test void recoveryIsRepeatableAndCompletesPreviouslyChosenLegacyCourseReview() throws Exception {
        UUID attempt = courseEssay();
        UUID oldJob = humanJob(attempt);
        assertEquals(1, recovery.run());
        assertEquals(0, recovery.run());
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM grading_jobs WHERE id=?", String.class, oldJob));
        assertEquals(1, reviewJobs(attempt).size());
        assertEquals(0, events(attempt));
        finish(reviewJobs(attempt).getFirst(), new BigDecimal("6.5"));
        assertEquals(1, events(attempt));
    }

    @Test void recoveryKeepsAnOldDraftAndFinishesInANewVersion() throws Exception {
        UUID attempt = courseEssay();
        UUID draft = UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_results(id,attempt_id,result_version,status) VALUES (?,?,1,'DRAFT')", draft, attempt);
        assertEquals(1, recovery.run());
        finish(reviewJobs(attempt).getFirst(), new BigDecimal("6.5"));
        assertEquals("DRAFT", jdbc.queryForObject("SELECT status FROM assessment_results WHERE id=?", String.class, draft));
        assertEquals(1, events(attempt));
        assertFalse(event(attempt, 2).path("data").path("partial").asBoolean());
    }

    @Test void recoveryScoresBlankAndLeavesUnsupportedAttemptUnchanged() {
        UUID blank = courseEssay(false);
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
            essayJobs.enqueueAi(essayJobs.submittedEssays(List.of(item(blank))), learner);
            jdbc.update("UPDATE grading_jobs SET status='FAILED' WHERE grading_mode='AI' AND submission_id IN (SELECT id FROM learner_submissions WHERE attempt_item_id=?)", item(blank));
        });
        UUID unsupported = courseEssay();
        UUID legacy = humanJob(unsupported);
        jdbc.update("UPDATE assessment_attempts SET attempt_type='MOCK' WHERE id=?", unsupported);
        assertEquals(1, recovery.run());
        assertTrue(reviewJobs(blank).isEmpty());
        assertEquals(1, events(blank));
        assertEquals("QUEUED", jdbc.queryForObject("SELECT status FROM grading_jobs WHERE id=?", String.class, legacy));
        assertTrue(reviewJobs(unsupported).isEmpty());
        assertEquals(0, recovery.run());
    }

    @Test void concurrentRecoveryWorkersCreateOnlyOneReviewPerLegacyEssay() throws Exception {
        UUID attempt = courseEssay();
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var work = java.util.stream.IntStream.range(0, 2).mapToObj(i -> pool.submit(() -> {
                ready.countDown();
                assertTrue(go.await(10, TimeUnit.SECONDS));
                return recovery.run();
            })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            int moved = 0;
            for (var future : work) moved += future.get(20, TimeUnit.SECONDS);
            assertEquals(1, moved);
        }
        assertEquals(1, reviewJobs(attempt).size());
        finish(reviewJobs(attempt).getFirst(), new BigDecimal("6.5"));
        assertEquals(1, events(attempt));
    }

    private Gate gate(String type, int essayCount, boolean objective, boolean send) {
        UUID version = UUID.randomUUID();
        List<ContentPackageProvider.Item> questions = new ArrayList<>();
        for (int i = 0; i < essayCount; i++) questions.add(new ContentPackageProvider.Item(UUID.randomUUID(), i + 1,
                "Discuss public transport " + i, List.of(), Map.of("type", "ESSAY", "task", "TASK_2", "passBand", 5.5), "",
                BigDecimal.ONE, List.of(new ContentPackageProvider.KnowledgePointWeight(UUID.randomUUID(), BigDecimal.ONE))));
        if (objective) questions.add(new ContentPackageProvider.Item(UUID.randomUUID(), essayCount + 1, "Choose B",
                List.of(new ContentPackageProvider.Option("B", "Correct", 1)), Map.of("type", "CHOICE", "correct", "B"), "Explanation",
                BigDecimal.ONE, List.of()));
        when(content.findPackageVersion(version)).thenReturn(Optional.of(new ContentPackageProvider.PackageVersion(version,
                UUID.randomUUID(), type, List.of(new ContentPackageProvider.Section(UUID.randomUUID(), "Test", "WRITING", "Write", 1, null, null, questions)))));
        UUID attempt = start.execute(new StartAssessmentAttemptCommand(learner, version, AttemptMode.STANDARD, AttemptChannel.WEB)).id();
        List<UUID> ids = jdbc.queryForList("SELECT i.id FROM attempt_items i JOIN attempt_sections s ON s.id=i.attempt_section_id WHERE s.attempt_id=? ORDER BY i.sort_order", UUID.class, attempt);
        for (UUID id : ids.subList(0, essayCount)) if (send) submissions.execute(new CreateLearnerSubmissionCommand(learner, id,
                "{}", Skill.WRITING, "A considered response about public transport.", null, "essay-" + id));
        if (objective) answers.execute(new SaveAttemptResponseCommand(learner, attempt, ids.getLast(), "{\"answer\":\"B\"}", 1, 0));
        submit.execute(new SubmitAssessmentAttemptCommand(learner, attempt));
        return new Gate(attempt, version, ids.subList(0, essayCount));
    }
    private List<UUID> reviewJobs(UUID attempt) {
        return jdbc.queryForList("SELECT j.id FROM test_examiner_reviews t JOIN grading_jobs j ON j.human_review_submission_id=t.review_submission_id WHERE t.attempt_id=? ORDER BY t.attempt_item_id", UUID.class, attempt);
    }
    private void claim(UUID job) throws Exception {
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", job).with(user(examiner.toString()).roles("EXAMINER"))).andExpect(status().isOk());
    }
    private void finish(UUID job, BigDecimal band) throws Exception {
        if (!"COMPLETED".equals(jdbc.queryForObject("SELECT status FROM grading_jobs WHERE id=?", String.class, job))) claim(job);
        reviews.complete(job, examiner, command(band));
    }
    private CompleteHumanReviewCommand command(BigDecimal band) {
        return new CompleteHumanReviewCommand(band, List.of("taskResponse", "coherence", "lexical", "grammar").stream()
                .map(code -> new CompleteHumanReviewCommand.Criterion(code, band, "Rõ ý.")).toList(),
                List.of(), List.of(), "Nhận xét của giáo viên.");
    }
    private int events(UUID attempt) { return count("SELECT count(*) FROM outbox_events WHERE event_type='AssessmentCompleted.v2' AND aggregate_id IN (SELECT id::text FROM assessment_results WHERE attempt_id=?)", attempt); }
    private JsonNode event(UUID attempt, int version) throws Exception {
        return json.readTree(jdbc.queryForObject("SELECT o.payload::text FROM outbox_events o JOIN assessment_results r ON r.id::text=o.aggregate_id WHERE o.event_type='AssessmentCompleted.v2' AND r.attempt_id=? AND r.result_version=?", String.class, attempt, version));
    }
    private record Gate(UUID attempt, UUID version, List<UUID> essays) {}
}
