package com.ieltspath.assessment.infrastructure.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.ExaminerQueueStore;
import com.ieltspath.assessment.infrastructure.persistence.adapter.JdbcExaminerQueueStore;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The read views of the review screens, on the real schema: the reviewer's own essays and the AI evaluation lists. */
@Testcontainers(disabledWithoutDocker = true)
class ReviewReadsIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");

    static JdbcTemplate jdbc;
    static JdbcExaminerQueueStore queue;

    @BeforeAll
    static void migrate() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        queue = new JdbcExaminerQueueStore(new NamedParameterJdbcTemplate(dataSource), new ObjectMapper());
    }

    // --- essays the reviewer claimed

    @Test
    void aClaimedQaEssayIsInMineUntilTheReviewIsSubmitted() {
        UUID me = UUID.randomUUID();
        UUID job = insertJob("QA_SAMPLE", "QUEUED", me);

        assertEquals(List.of(job), ids(queue.claimedQaBy(me, 0, 20)));

        jdbc.update("UPDATE grading_jobs SET status = 'COMPLETED' WHERE id = ?", job);
        assertEquals(List.of(), ids(queue.claimedQaBy(me, 0, 20)));
    }

    @Test
    void mineHoldsOnlyMyQaEssays() {
        UUID me = UUID.randomUUID();
        UUID someoneElse = UUID.randomUUID();
        UUID mineQa = insertJob("QA_SAMPLE", "QUEUED", me);
        insertJob("QA_SAMPLE", "QUEUED", someoneElse);
        insertJob("QA_SAMPLE", "QUEUED", null);
        insertJob("HUMAN_CREDIT", "QUEUED", me);

        assertEquals(List.of(mineQa), ids(queue.claimedQaBy(me, 0, 20)));
    }

    @Test
    void mineIsPagedAndCountsEveryEssay() {
        UUID me = UUID.randomUUID();
        for (int i = 0; i < 3; i++) insertJob("QA_SAMPLE", "QUEUED", me);

        ExaminerQueueStore.QueuePage first = queue.claimedQaBy(me, 0, 2);
        ExaminerQueueStore.QueuePage second = queue.claimedQaBy(me, 1, 2);

        assertEquals(2, first.content().size());
        assertEquals(1, second.content().size());
        assertEquals(3, first.totalElements());
        assertEquals(3, second.totalElements());
    }

    // --- AI evaluation lists

    private static List<UUID> ids(ExaminerQueueStore.QueuePage page) {
        return page.content().stream().map(ExaminerQueueStore.QueueEntry::id).toList();
    }

    private static UUID insertJob(String reason, String status, UUID assignedTo) {
        UUID reviewSubmission = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO human_review_submissions(id,request_id,learner_id,source_submission_id,source,task,
                    prompt_snapshot,essay_text,rubric_snapshot)
                VALUES (?,?,?,?,'LESSON','TASK_2','{}'::jsonb,'essay','{}'::jsonb)
                """, reviewSubmission, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        UUID job = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO grading_jobs(id,human_review_submission_id,user_id,skill,grading_mode,status,
                    idempotency_key,reason,assigned_examiner_id,claimed_at)
                VALUES (?,?,?,'WRITING','HUMAN',?,?,?,?,CASE WHEN ?::uuid IS NULL THEN NULL ELSE CURRENT_TIMESTAMP END)
                """, job, reviewSubmission, UUID.randomUUID(), status, "test:" + job, reason, assignedTo, assignedTo);
        return job;
    }
}
