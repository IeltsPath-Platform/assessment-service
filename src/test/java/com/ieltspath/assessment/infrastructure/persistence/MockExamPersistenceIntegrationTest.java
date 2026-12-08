package com.ieltspath.assessment.infrastructure.persistence;

import com.ieltspath.assessment.application.port.MockAttemptStarts;
import com.ieltspath.assessment.application.usecase.MockExamSweeper;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The mock exam's limit, its running list and its clock, against a real database. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"spring.config.import=", "spring.cloud.config.enabled=false", "eureka.client.enabled=false",
        "app.auth.internal-jwt-issuer=urn:test:gateway", "app.auth.internal-jwt-secret=dGVzdC1vbmx5LWludGVybmFsLWp3dC1zaWduaW5nLWtleQ==",
        "assessment.mock.sweep-ms=3600000"})
class MockExamPersistenceIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired AssessmentAttemptRepository attempts;
    @Autowired MockExamSweeper sweeper;
    @Autowired MockAttemptStarts starts;
    @Autowired JdbcTemplate jdbc;

    @Test
    void theLimitCountsOnlyMockAttemptsThatWereNotCancelledInTheLastDay() {
        UUID learner = UUID.randomUUID();
        Instant now = Instant.now();
        insert(learner, "MOCK", "IN_PROGRESS", now.minusSeconds(60));
        insert(learner, "MOCK", "SUBMITTED", now.minusSeconds(3600));
        insert(learner, "MOCK", "CANCELLED", now.minusSeconds(120));
        insert(learner, "MOCK", "SUBMITTED", now.minusSeconds(90_000));
        insert(learner, "PLACEMENT", "IN_PROGRESS", now.minusSeconds(30));
        insert(UUID.randomUUID(), "MOCK", "IN_PROGRESS", now.minusSeconds(30));

        assertEquals(2, attempts.countMockAttemptsSince(learner, now.minusSeconds(86_400)));
    }

    @Test
    void aRefundableExamGivesItsSlotBackLikeACancelledOne() {
        UUID learner = UUID.randomUUID();
        Instant now = Instant.now();
        UUID gradedInFull = insert(learner, "MOCK", "SUBMITTED", now.minusSeconds(300));
        UUID notGraded = insert(learner, "MOCK", "SUBMITTED", now.minusSeconds(200));
        jdbc.update("INSERT INTO assessment_results (attempt_id, result_version, status, overall_band, partial) "
                + "VALUES (?, 1, 'COMPLETED', 6.5, false)", gradedInFull);
        jdbc.update("INSERT INTO assessment_results (attempt_id, result_version, status, partial, refundable) "
                + "VALUES (?, 1, 'COMPLETED', true, true)", notGraded);

        assertEquals(1, attempts.countMockAttemptsSince(learner, now.minusSeconds(86_400)));
    }

    @Test
    void onlyRunningMockExamsAreListedAndLocked() {
        UUID running = insert(UUID.randomUUID(), "MOCK", "IN_PROGRESS", Instant.now());
        UUID done = insert(UUID.randomUUID(), "MOCK", "SUBMITTED", Instant.now());
        UUID practice = insert(UUID.randomUUID(), "TOPIC_GATE", "IN_PROGRESS", Instant.now());

        List<UUID> listed = attempts.findRunningMockAttemptIds(500);

        assertTrue(listed.contains(running));
        assertTrue(!listed.contains(done) && !listed.contains(practice));
        assertTrue(attempts.lockRunningById(running).isPresent());
        assertTrue(attempts.lockRunningById(done).isEmpty());
    }

    @Test
    void theSweepLocksASkillThatRanOutAndOpensTheNextOneAtItsDeadline() {
        Instant started = Instant.now().minusSeconds(40 * 60);
        UUID attempt = insert(UUID.randomUUID(), "MOCK", "IN_PROGRESS", started);
        UUID listening = section(attempt, 1, "LISTENING", 1800, started);
        UUID reading = section(attempt, 2, "READING", 3600, null);
        UUID writing = section(attempt, 3, "WRITING", 3600, null);

        sweeper.sweep(attempt);

        Instant deadline = started.plusSeconds(1800);
        assertEquals(deadline.toEpochMilli(), completedAt(listening).toEpochMilli());
        assertEquals(deadline.toEpochMilli(), startedAt(reading).toEpochMilli());
        assertNull(completedAt(reading));
        assertNull(startedAt(writing));
        assertEquals("IN_PROGRESS", statusOf(attempt));
    }

    @Test
    void theSweepSubmitsAnExamWhoseLastSkillHasRunOut() {
        Instant started = Instant.now().minusSeconds(3 * 3600);
        UUID attempt = insert(UUID.randomUUID(), "MOCK", "IN_PROGRESS", started);
        UUID listening = section(attempt, 1, "LISTENING", 1800, started);
        UUID speaking = section(attempt, 2, "SPEAKING", 840, null);

        sweeper.sweep(attempt);

        assertEquals("SUBMITTED", statusOf(attempt));
        assertNotNull(completedAt(listening));
        assertEquals(started.plusSeconds(1800 + 840).toEpochMilli(), completedAt(speaking).toEpochMilli());
        Timestamp submitted = jdbc.queryForObject("SELECT submitted_at FROM assessment_attempts WHERE id=?",
                Timestamp.class, attempt);
        assertEquals(started.plusSeconds(1800 + 840).toEpochMilli(), submitted.toInstant().toEpochMilli());
    }

    @Test
    void aStartRequestIsRememberedForItsLearnerOnlyAndGoesWithItsAttempt() {
        UUID learner = UUID.randomUUID();
        UUID attempt = insert(learner, "MOCK", "IN_PROGRESS", Instant.now());
        UUID request = UUID.randomUUID();

        starts.record(request, learner, attempt);

        assertEquals(attempt, starts.findAttemptId(request, learner).orElseThrow());
        assertTrue(starts.findAttemptId(request, UUID.randomUUID()).isEmpty());
        assertTrue(starts.usedByAnotherLearner(request, UUID.randomUUID()));
        assertTrue(!starts.usedByAnotherLearner(request, learner));

        jdbc.update("DELETE FROM assessment_attempts WHERE id=?", attempt);
        assertTrue(starts.findAttemptId(request, learner).isEmpty());
    }

    private UUID insert(UUID learner, String type, String status, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO assessment_attempts(id,user_id,package_version_id,attempt_type,mode,channel,status,started_at,created_at,updated_at) "
                        + "VALUES(?,?,?,?,'TIMED','WEB',?,?,?,?)", id, learner, UUID.randomUUID(), type, status,
                Timestamp.from(createdAt), Timestamp.from(createdAt), Timestamp.from(createdAt));
        return id;
    }

    private UUID section(UUID attempt, int order, String skill, int limit, Instant startedAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO attempt_sections(id,attempt_id,content_section_id,sort_order,section_snapshot,started_at) "
                        + "VALUES(?,?,?,?,?::jsonb,?)", id, attempt, UUID.randomUUID(), order,
                "{\"skill\":\"" + skill + "\",\"timeLimitSeconds\":" + limit + "}",
                startedAt == null ? null : Timestamp.from(startedAt));
        return id;
    }

    private Instant startedAt(UUID section) {
        Timestamp value = jdbc.queryForObject("SELECT started_at FROM attempt_sections WHERE id=?", Timestamp.class, section);
        return value == null ? null : value.toInstant();
    }

    private Instant completedAt(UUID section) {
        Timestamp value = jdbc.queryForObject("SELECT completed_at FROM attempt_sections WHERE id=?", Timestamp.class, section);
        return value == null ? null : value.toInstant();
    }

    private String statusOf(UUID attempt) {
        return jdbc.queryForObject("SELECT status FROM assessment_attempts WHERE id=?", String.class, attempt);
    }
}
