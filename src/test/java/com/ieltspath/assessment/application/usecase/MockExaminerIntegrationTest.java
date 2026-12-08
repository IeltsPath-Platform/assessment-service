package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.ExaminerDirectory;
import com.ieltspath.assessment.infrastructure.client.AccessHumanGradingCreditClient;
import com.ieltspath.assessment.infrastructure.client.AccessLearnerEntitlementClient;
import com.ieltspath.commonstorage.ObjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Asking an examiner about a mock exam, through to the examiner's band replacing the AI's in the result. */
class MockExaminerIntegrationTest extends ExaminerIntegrationSupport {
    @MockitoBean AccessHumanGradingCreditClient credits;
    @MockitoBean AccessLearnerEntitlementClient entitlement;
    @MockitoBean ObjectStorage storage;

    private static final String ESSAY = "word ".repeat(60).trim();

    private UUID attempt;

    @BeforeEach
    void anExamGradedByTheAi() {
        jdbc.update("DELETE FROM human_reviews WHERE grading_job_id IN "
                + "(SELECT id FROM grading_jobs WHERE human_review_submission_id IS NOT NULL)");
        jdbc.update("DELETE FROM grading_jobs WHERE human_review_submission_id IS NOT NULL");
        jdbc.update("DELETE FROM human_review_submissions");
        when(examinerDirectory.find(examiner)).thenReturn(Optional.of(new ExaminerDirectory.Examiner(examiner, true, 10)));
        when(credits.consumeMock(any(), any())).thenReturn(true);
        when(entitlement.premium()).thenReturn(true);
        when(storage.signedDownloadUrl(any(), any(), any(Duration.class))).thenReturn("https://signed.example/take");

        attempt = UUID.randomUUID();
        Timestamp submitted = Timestamp.from(Instant.now().minusSeconds(3600));
        jdbc.update("INSERT INTO assessment_attempts(id,user_id,package_version_id,attempt_type,mode,channel,status,"
                        + "started_at,submitted_at,created_at,updated_at) VALUES(?,?,?,'MOCK','TIMED','WEB','SUBMITTED',?,?,?,?)",
                attempt, learner, UUID.randomUUID(), submitted, submitted, submitted, submitted);
        UUID writing = section(3, "WRITING");
        essay(item(writing, 1, "TASK_1"), 5.0);
        essay(item(writing, 2, "TASK_2"), 5.0);
        UUID speaking = section(4, "SPEAKING");
        recording(item(speaking, 1, null));
        UUID result = UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_results(id,attempt_id,result_version,status,overall_band,completed_at,partial) "
                + "VALUES(?,?,1,'COMPLETED',5.5,?,false)", result, attempt, submitted);
        score(result, "LISTENING", 6.0, "AUTO");
        score(result, "READING", 6.0, "AUTO");
        score(result, "WRITING", 5.0, "AI");
        score(result, "SPEAKING", 5.0, "AI");
    }

    @Test
    void theExaminersBandsReplaceTheAisAndTheOverallBandIsWorkedOutAgain() throws Exception {
        String learnerToken = "Bearer " + internalToken(learner, "CUSTOMER");
        mvc.perform(get("/api/assessments/attempts/{id}/mock-examiner", attempt).header("Authorization", learnerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.premium").value(true))
                .andExpect(jsonPath("$.skills[0].credits").value(2))
                .andExpect(jsonPath("$.skills[1].credits").value(1));

        // Asking twice spends the credits once per essay.
        for (int request = 0; request < 2; request++) {
            ask(learnerToken, "WRITING").andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.skills[0].status").value("PENDING"))
                    .andExpect(jsonPath("$.skills[0].reviews.length()").value(2));
        }
        verify(credits, times(2)).consumeMock(any(), any());
        mvc.perform(get("/api/assessments/attempts/{id}/mock-result", attempt).header("Authorization", learnerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.overallBand").value(5.5))
                .andExpect(jsonPath("$.pendingExaminerSkills").isEmpty());

        grade(jobOf("TASK_1"), 7.0, "TA");
        // One of two essays graded: the result is not touched yet.
        assertEquals(1, count("SELECT count(*) FROM assessment_results WHERE attempt_id=?", attempt));
        grade(jobOf("TASK_2"), 7.0, "TA");

        assertEquals(new BigDecimal("7.0"), latestBand("WRITING"));
        assertEquals("HUMAN", latestSource("WRITING"));
        assertEquals(new BigDecimal("6.0"), latestBand("LISTENING"));
        assertEquals(new BigDecimal("6.0"), jdbc.queryForObject("SELECT overall_band FROM assessment_results "
                + "WHERE attempt_id=? ORDER BY result_version DESC LIMIT 1", BigDecimal.class, attempt));
        assertEquals(0, count("SELECT count(*) FROM outbox_events WHERE event_type='assessment.human-review-completed.v1' "
                + "AND payload->>'learnerId'=?", learner.toString()), "Learning has no essay of its own for a mock exam");

        ask(learnerToken, "SPEAKING").andExpect(status().isAccepted());
        UUID speakingJob = jdbc.queryForObject("SELECT j.id FROM grading_jobs j JOIN mock_examiner_reviews m "
                + "ON m.review_submission_id=j.human_review_submission_id WHERE m.attempt_id=? AND m.skill='SPEAKING'",
                UUID.class, attempt);
        claim(speakingJob);
        mvc.perform(get("/api/assessments/grading-jobs/{id}/recordings/0/url", speakingJob)
                        .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER")))
                .andExpect(status().isOk());
        complete(speakingJob, 7.0, "\"FC\",\"LR\",\"GRA\",\"PR\"");

        assertEquals(new BigDecimal("7.0"), latestBand("SPEAKING"));
        assertEquals(new BigDecimal("7.0"), latestBand("WRITING"), "the earlier examiner band stays");
        mvc.perform(get("/api/assessments/attempts/{id}/mock-result", attempt).header("Authorization", learnerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.overallBand").value(6.5));
    }

    @Test
    void anotherLearnerCannotAskAboutTheExam() throws Exception {
        ask("Bearer " + internalToken(UUID.randomUUID(), "CUSTOMER"), "WRITING").andExpect(status().isNotFound());
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions"));
    }

    private org.springframework.test.web.servlet.ResultActions ask(String token, String skill) throws Exception {
        return mvc.perform(post("/api/assessments/attempts/{id}/mock-examiner/{skill}", attempt, skill)
                .header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"examinerId\":\"" + examiner + "\"}"));
    }

    private UUID jobOf(String task) {
        return jdbc.queryForObject("SELECT j.id FROM grading_jobs j JOIN human_review_submissions h "
                        + "ON h.id=j.human_review_submission_id JOIN mock_examiner_reviews m ON m.review_submission_id=h.id "
                        + "WHERE m.attempt_id=? AND h.task=?", UUID.class, attempt, task);
    }

    private void grade(UUID job, double band, String firstCriterion) throws Exception {
        claim(job);
        complete(job, band, "\"" + firstCriterion + "\",\"CC\",\"LR\",\"GRA\"");
    }

    private void claim(UUID job) throws Exception {
        mvc.perform(post("/api/assessments/grading-jobs/{id}/claim", job)
                .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER"))).andExpect(status().isOk());
    }

    private void complete(UUID job, double band, String codes) throws Exception {
        StringBuilder criteria = new StringBuilder();
        for (String code : codes.split(",")) {
            if (!criteria.isEmpty()) criteria.append(',');
            criteria.append("{\"criterion\":").append(code).append(",\"band\":").append(band).append(",\"comment\":\"Ok.\"}");
        }
        mvc.perform(post("/api/assessments/grading-jobs/{id}/human-review", job)
                        .header("Authorization", "Bearer " + internalToken(examiner, "EXAMINER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"band\":" + band + ",\"criteria\":[" + criteria + "],\"errorCodes\":[],\"feedback\":\"Tốt.\"}"))
                .andExpect(status().isNoContent());
    }

    private BigDecimal latestBand(String skill) {
        return jdbc.queryForObject("SELECT s.band FROM skill_scores s JOIN assessment_results r ON r.id=s.result_id "
                + "WHERE r.attempt_id=? AND s.skill=? ORDER BY r.result_version DESC LIMIT 1", BigDecimal.class, attempt, skill);
    }

    private String latestSource(String skill) {
        return jdbc.queryForObject("SELECT s.grading_source FROM skill_scores s JOIN assessment_results r "
                + "ON r.id=s.result_id WHERE r.attempt_id=? AND s.skill=? ORDER BY r.result_version DESC LIMIT 1",
                String.class, attempt, skill);
    }

    private UUID section(int order, String skill) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO attempt_sections(id,attempt_id,content_section_id,sort_order,section_snapshot) "
                + "VALUES(?,?,?,?,?::jsonb)", id, attempt, UUID.randomUUID(), order, "{\"skill\":\"" + skill + "\"}");
        return id;
    }

    private UUID item(UUID section, int order, String task) {
        UUID id = UUID.randomUUID();
        String answer = task == null ? "{}" : "{\"answerSpec\":{\"type\":\"ESSAY\",\"task\":\"" + task + "\"}}";
        jdbc.update("INSERT INTO attempt_items(id,attempt_section_id,question_version_id,sort_order,question_snapshot,"
                + "answer_snapshot) VALUES(?,?,?,?,'{\"stem\":\"Discuss\"}'::jsonb,?::jsonb)", id, section, UUID.randomUUID(),
                order, answer);
        return id;
    }

    private void essay(UUID item, double aiBand) {
        UUID submission = UUID.randomUUID();
        jdbc.update("INSERT INTO learner_submissions(id,user_id,attempt_item_id,prompt_snapshot,skill,text_payload,status,"
                + "submission_key) VALUES(?,?,?,'{}'::jsonb,'WRITING',?,'SUBMITTED',?)", submission, learner, item, ESSAY,
                "mock-essay-" + submission);
        jdbc.update("INSERT INTO grading_jobs(id,submission_id,user_id,skill,grading_mode,status,point_cost_snapshot,idempotency_key,llm_band,completed_at) "
                + "VALUES(?,?,?,'WRITING','AI','COMPLETED',0,?,?,CURRENT_TIMESTAMP)", UUID.randomUUID(), submission, learner,
                "mock-ai-" + submission, aiBand);
    }

    private void recording(UUID item) {
        UUID submission = UUID.randomUUID();
        jdbc.update("INSERT INTO learner_submissions(id,user_id,attempt_item_id,prompt_snapshot,skill,audio_reference,status,"
                + "submission_key) VALUES(?,?,?,'{}'::jsonb,'SPEAKING',?,'SUBMITTED',?)", submission, learner, item,
                "speaking/" + learner + "/" + UUID.randomUUID() + ".webm", "mock-take-" + submission);
    }

    private void score(UUID result, String skill, double band, String source) {
        jdbc.update("INSERT INTO skill_scores(id,result_id,skill,band,grading_source) VALUES(?,?,?,?,?)",
                UUID.randomUUID(), result, skill, band, source);
    }
}
