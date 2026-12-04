package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.command.CreateLearnerSubmissionCommand;
import com.ieltspath.assessment.application.command.StartAssessmentAttemptCommand;
import com.ieltspath.assessment.application.command.SubmitAssessmentAttemptCommand;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.ContentPackageProvider.Item;
import com.ieltspath.assessment.application.port.ContentPackageProvider.KnowledgePointWeight;
import com.ieltspath.assessment.application.port.ContentPackageProvider.Option;
import com.ieltspath.assessment.application.port.ContentPackageProvider.PackageVersion;
import com.ieltspath.assessment.application.port.ContentPackageProvider.Section;
import com.ieltspath.events.assessment.EssayGradingCompletedV1;
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.domain.vo.Skill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.cloud.config.enabled=false",
        "eureka.client.enabled=false",
        "app.auth.internal-jwt-issuer=urn:test:gateway",
        "assessment.outbox.relay.enabled=false"
})
class GateEssayGradingIntegrationTest {
    private static final byte[] INTERNAL_KEY = new byte[32];
    static { new SecureRandom().nextBytes(INTERNAL_KEY); }

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.auth.internal-jwt-secret", () -> Base64.getEncoder().encodeToString(INTERNAL_KEY));
    }

    @MockitoBean ContentPackageProvider content;
    @Autowired StartAssessmentAttemptUseCase start;
    @Autowired CreateLearnerSubmissionUseCase createSubmission;
    @Autowired SubmitAssessmentAttemptUseCase submit;
    @Autowired ApplyEssayGradingResultUseCase learningResults;
    @Autowired ResendSilentEssayGradingUseCase resend;
    @Autowired JdbcTemplate jdbc;

    private final UUID userId = UUID.randomUUID();

    @ParameterizedTest
    @ValueSource(strings = {"TOPIC_TEST", "PRACTICE_TEST"})
    void submittedGateEssayIsQueuedThenCompletesResultAndOutboxAfterSuccessfulAiGrade(String packageType) {
        UUID attemptId = startAttempt(packageType);
        UUID itemId = itemId(attemptId);
        createSubmission.execute(new CreateLearnerSubmissionCommand(userId, itemId, "{\"task\":\"TASK_2\"}",
                Skill.WRITING, "A considered response to the question.", null, "gate-essay-submit-" + attemptId));

        submit.execute(new SubmitAssessmentAttemptCommand(userId, attemptId));

        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE submission_id IN " +
                "(SELECT id FROM learner_submissions WHERE attempt_item_id = ?)", itemId));
        assertEquals("AI", jdbc.queryForObject("SELECT grading_mode FROM grading_jobs WHERE submission_id IN " +
                "(SELECT id FROM learner_submissions WHERE attempt_item_id = ?)", String.class, itemId));
        assertEquals("PROCESSING", jdbc.queryForObject("SELECT status FROM grading_jobs WHERE submission_id IN " +
                "(SELECT id FROM learner_submissions WHERE attempt_item_id = ?)", String.class, itemId));
        assertEquals(1, requests(attemptId), "Learning was asked once");
        assertEquals(0, count("SELECT count(*) FROM assessment_results WHERE attempt_id = ?", attemptId));
        assertEquals(0, count("""
                SELECT count(*) FROM outbox_events o
                WHERE o.event_type = 'AssessmentCompleted.v2'
                  AND o.aggregate_id IN (SELECT id::text FROM assessment_results WHERE attempt_id = ?)
                """, attemptId));

        learningReplies(attemptId, itemId, EssayGradingCompletedV1.GRADED, new BigDecimal("6.0"), "Bài viết rõ ý.", null);

        assertEquals("COMPLETED", jdbc.queryForObject("SELECT status FROM grading_jobs WHERE submission_id IN " +
                "(SELECT id FROM learner_submissions WHERE attempt_item_id = ?)", String.class, itemId));
        assertEquals("Bài viết rõ ý.", jdbc.queryForObject("SELECT llm_feedback->>'summary' FROM grading_jobs " +
                "WHERE submission_id IN (SELECT id FROM learner_submissions WHERE attempt_item_id = ?)", String.class, itemId));
        assertEquals(1, count("SELECT count(*) FROM assessment_results WHERE attempt_id = ? AND status = 'COMPLETED'",
                attemptId));
        assertEquals(1, count("SELECT count(*) FROM outbox_events WHERE event_type = 'AssessmentCompleted.v2' AND aggregate_id IN " +
                "(SELECT id::text FROM assessment_results WHERE attempt_id = ?)", attemptId));
        assertEquals(1, count("SELECT count(*) FROM item_results ir JOIN assessment_results r ON r.id = ir.result_id " +
                "WHERE r.attempt_id = ? AND ir.attempt_item_id = ? AND ir.is_correct = TRUE AND ir.score = 1", attemptId, itemId));
    }

    @ParameterizedTest
    @ValueSource(strings = {"COURSE_TEST", "PRACTICE_TEST"})
    void providerFailureCreatesHumanFallbackWithoutCompletingTheGate(String packageType) {
        UUID attemptId = startAttempt(packageType);
        UUID itemId = itemId(attemptId);
        createSubmission.execute(new CreateLearnerSubmissionCommand(userId, itemId, "{}", Skill.WRITING,
                "Submitted essay", null, "gate-essay-failure-" + attemptId));
        submit.execute(new SubmitAssessmentAttemptCommand(userId, attemptId));
        learningReplies(attemptId, itemId, EssayGradingCompletedV1.FAILED, null, null, "GRADING_FAILED");
        // A course test already has its examiner job for the course policy; the others get one with the failure reason.
        assertEquals("COURSE_TEST".equals(packageType) ? "COURSE_GATE_POLICY" : "LLM_FAILED", humanReason(itemId));

        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE submission_id IN " +
                "(SELECT id FROM learner_submissions WHERE attempt_item_id = ?) AND grading_mode = 'AI' AND status = 'FAILED'",
                itemId));
        assertEquals(1, count("SELECT count(*) FROM grading_jobs WHERE submission_id IN " +
                "(SELECT id FROM learner_submissions WHERE attempt_item_id = ?) AND grading_mode = 'HUMAN' AND status = 'QUEUED'",
                itemId));
        assertEquals(1, count("SELECT count(*) FROM human_reviews hr JOIN grading_jobs gj ON gj.id = hr.grading_job_id " +
                "WHERE gj.submission_id IN (SELECT id FROM learner_submissions WHERE attempt_item_id = ?) AND hr.status = 'QUEUED'",
                itemId));
        assertEquals(0, count("SELECT count(*) FROM assessment_results WHERE attempt_id = ?", attemptId));
        assertEquals(0, count("""
                SELECT count(*) FROM outbox_events o
                WHERE o.event_type = 'AssessmentCompleted.v2'
                  AND o.aggregate_id IN (SELECT id::text FROM assessment_results WHERE attempt_id = ?)
                """, attemptId));
    }

    @Test
    void mockEssayStaysOnHumanPathAndDoesNotCreateAiJob() {
        UUID attemptId = startAttempt("MOCK_TEST");
        UUID itemId = itemId(attemptId);
        createSubmission.execute(new CreateLearnerSubmissionCommand(userId, itemId, "{}", Skill.WRITING,
                "Submitted essay", null, "mock-essay-" + attemptId));

        submit.execute(new SubmitAssessmentAttemptCommand(userId, attemptId));

        assertEquals(0, count("SELECT count(*) FROM grading_jobs WHERE submission_id IN " +
                "(SELECT id FROM learner_submissions WHERE attempt_item_id = ?) AND grading_mode = 'AI'", itemId));
        assertEquals(0, count("SELECT count(*) FROM assessment_results WHERE attempt_id = ?", attemptId));
        assertEquals(0, count("""
                SELECT count(*) FROM outbox_events o
                WHERE o.event_type = 'AssessmentCompleted.v2'
                  AND o.aggregate_id IN (SELECT id::text FROM assessment_results WHERE attempt_id = ?)
                """, attemptId));
    }

    @Test
    void anEssayPastTheDailyAllowanceGoesToAnExaminerWithTheQuotaReason() {
        UUID attemptId = startAttempt("TOPIC_TEST");
        UUID itemId = itemId(attemptId);
        createSubmission.execute(new CreateLearnerSubmissionCommand(userId, itemId, "{}", Skill.WRITING,
                "Submitted essay", null, "gate-essay-limit-" + attemptId));
        submit.execute(new SubmitAssessmentAttemptCommand(userId, attemptId));

        learningReplies(attemptId, itemId, EssayGradingCompletedV1.FAILED, null, null, "DAILY_LIMIT_REACHED");

        assertEquals("LLM_QUOTA", humanReason(itemId));
        assertEquals("FAILED", aiStatus(itemId));
        assertEquals(0, count("SELECT count(*) FROM assessment_results WHERE attempt_id = ?", attemptId));
    }

    @Test
    void aRequestLearningNeverAnswersIsSentAgainTwiceThenGoesToAnExaminer() {
        UUID attemptId = startAttempt("TOPIC_TEST");
        UUID itemId = itemId(attemptId);
        createSubmission.execute(new CreateLearnerSubmissionCommand(userId, itemId, "{}", Skill.WRITING,
                "Submitted essay", null, "gate-essay-silent-" + attemptId));
        submit.execute(new SubmitAssessmentAttemptCommand(userId, attemptId));
        assertEquals(1, requests(attemptId));

        assertEquals(0, resend.run(), "nothing is sent again before the wait is over");
        waitedLongEnough(itemId);
        assertEquals(1, resend.run());
        assertEquals(2, requests(attemptId));
        assertEquals(1, distinctRequestIds(attemptId), "Learning sees the same request id, so it applies it once");
        assertEquals("PROCESSING", aiStatus(itemId));

        waitedLongEnough(itemId);
        assertEquals(1, resend.run());
        assertEquals(3, requests(attemptId));
        assertEquals("PROCESSING", aiStatus(itemId));

        waitedLongEnough(itemId);
        assertEquals(1, resend.run());
        assertEquals(3, requests(attemptId), "no third resend");
        assertEquals("FAILED", aiStatus(itemId));
        assertEquals("LLM_FAILED", humanReason(itemId));

        // A late answer for a job that has moved on changes nothing.
        learningResults.apply(UUID.randomUUID(), new EssayGradingCompletedV1.Data(attemptId, userId, List.of(
                new EssayGradingCompletedV1.Item(itemId, EssayGradingCompletedV1.GRADED, new BigDecimal("6.0"), "Late",
                        List.of(), List.of(), "WT2@1+tplv3", null))));
        assertEquals("FAILED", aiStatus(itemId));
        assertEquals(0, count("SELECT count(*) FROM assessment_results WHERE attempt_id = ?", attemptId));
    }

    @Test
    void anEssayWithoutATaskCannotBeSentToLearningSoItGoesStraightToAnExaminer() {
        UUID attemptId = startAttempt("TOPIC_TEST", Map.of("type", "ESSAY", "minWords", 250, "passBand", 5.5));
        UUID itemId = itemId(attemptId);
        createSubmission.execute(new CreateLearnerSubmissionCommand(userId, itemId, "{}", Skill.WRITING,
                "Submitted essay", null, "gate-essay-notask-" + attemptId));

        submit.execute(new SubmitAssessmentAttemptCommand(userId, attemptId));

        assertEquals(0, requests(attemptId), "nothing was sent");
        assertEquals("FAILED", aiStatus(itemId));
        assertEquals("LLM_FAILED", humanReason(itemId));
    }

    private void learningReplies(UUID attemptId, UUID itemId, String status, BigDecimal band, String summary,
                                 String failureCode) {
        learningResults.apply(UUID.randomUUID(), new EssayGradingCompletedV1.Data(attemptId, userId, List.of(
                new EssayGradingCompletedV1.Item(itemId, status, band, summary, List.of(), List.of(),
                        band == null ? null : "WRITING_TASK_2@1+tplv3", failureCode))));
    }

    private void waitedLongEnough(UUID itemId) {
        jdbc.update("UPDATE grading_jobs SET processing_started_at = now() - interval '11 minutes' WHERE submission_id IN " +
                "(SELECT id FROM learner_submissions WHERE attempt_item_id = ?) AND grading_mode = 'AI' AND status = 'PROCESSING'",
                itemId);
    }

    private int requests(UUID attemptId) {
        return count("SELECT count(*) FROM outbox_events WHERE event_type = 'EssayGradingRequested.v1' AND aggregate_id = ?",
                attemptId.toString());
    }

    private int distinctRequestIds(UUID attemptId) {
        return count("SELECT count(DISTINCT payload->>'event_id') FROM outbox_events WHERE event_type = " +
                "'EssayGradingRequested.v1' AND aggregate_id = ?", attemptId.toString());
    }

    private String aiStatus(UUID itemId) {
        return jdbc.queryForObject("SELECT status FROM grading_jobs WHERE grading_mode = 'AI' AND submission_id IN " +
                "(SELECT id FROM learner_submissions WHERE attempt_item_id = ?)", String.class, itemId);
    }

    private String humanReason(UUID itemId) {
        return jdbc.queryForObject("SELECT reason FROM grading_jobs WHERE grading_mode = 'HUMAN' AND submission_id IN " +
                "(SELECT id FROM learner_submissions WHERE attempt_item_id = ?)", String.class, itemId);
    }

    private UUID startAttempt(String packageType) {
        return startAttempt(packageType, Map.of("type", "ESSAY", "task", "TASK_2", "minWords", 250, "passBand", 5.5));
    }

    private UUID startAttempt(String packageType, Map<String, Object> essaySpec) {
        UUID versionId = UUID.randomUUID();
        UUID knowledgePointId = UUID.randomUUID();
        Item essay = new Item(UUID.randomUUID(), 1, "Discuss the topic", List.<Option>of(), essaySpec,
                "Essay explanation", BigDecimal.ONE, List.of(new KnowledgePointWeight(knowledgePointId, BigDecimal.ONE)));
        Section section = new Section(UUID.randomUUID(), "Writing", "WRITING", "Write an essay", 1, null, null,
                List.of(essay));
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(new PackageVersion(versionId,
                UUID.randomUUID(), packageType, List.of(section))));
        return start.execute(new StartAssessmentAttemptCommand(userId, versionId, AttemptMode.STANDARD,
                AttemptChannel.WEB)).id();
    }

    private UUID itemId(UUID attemptId) {
        return jdbc.queryForObject("SELECT i.id FROM attempt_items i JOIN attempt_sections s ON s.id = i.attempt_section_id " +
                "WHERE s.attempt_id = ?", UUID.class, attemptId);
    }

    private int count(String sql, Object... args) {
        Integer count = jdbc.queryForObject(sql, Integer.class, args);
        return count == null ? 0 : count;
    }
}
