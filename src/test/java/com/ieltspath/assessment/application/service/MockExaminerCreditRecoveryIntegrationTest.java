package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.ExaminerDirectory;
import com.ieltspath.assessment.application.port.HumanGradingCreditPort;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.application.port.MockExaminerCreditIntents;
import com.ieltspath.assessment.application.port.MockExaminerStore;
import com.ieltspath.assessment.domain.exception.ExaminerUnavailableException;
import com.ieltspath.assessment.infrastructure.persistence.adapter.JdbcMockExaminerCreditIntents;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Real PostgreSQL transactions prove the local fence; Access's terminal fence has its own integration tests. */
@Testcontainers(disabledWithoutDocker = true)
class MockExaminerCreditRecoveryIntegrationTest {
    @Container private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");
    private static PGSimpleDataSource source;
    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private JdbcMockExaminerCreditIntents intents;
    private HumanGradingCreditPort credits;
    private HumanReviewService reviews;
    private MockExaminerStore store;
    private ExaminerDirectory examiners;
    private MockExaminerCreditRecovery recovery;
    private MockExaminerCreditIntents.Intent intent;
    private UUID key;
    private UUID user;

    @BeforeAll
    static void migrate() {
        source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
    }

    @BeforeEach
    void pendingIntent() {
        jdbc = new JdbcTemplate(source);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        var json = new ObjectMapper();
        intents = new JdbcMockExaminerCreditIntents(jdbc, json);
        credits = mock(HumanGradingCreditPort.class);
        reviews = mock(HumanReviewService.class);
        store = mock(MockExaminerStore.class);
        examiners = mock(ExaminerDirectory.class);
        recovery = new MockExaminerCreditRecovery(intents, store, credits, reviews, examiners, transaction);
        user = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        UUID examiner = UUID.randomUUID();
        key = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO assessment_attempts(id,user_id,package_version_id,attempt_type,mode,channel,status)
                VALUES (?,?,?,'MOCK','TIMED','WEB','SUBMITTED')
                """, attempt, user, UUID.randomUUID());
        intent = new MockExaminerCreditIntents.Intent(UUID.randomUUID(), user, attempt, "WRITING", examiner, "PENDING");
        var review = new HumanReviewStore.CreateReview(key, user, key, "MOCK", "WRITING", "TASK_1",
                json.createObjectNode().put("stem", "Describe"), "word ".repeat(60), json.createObjectNode(), null, examiner);
        transaction.executeWithoutResult(status -> intents.prepare(intent,
                List.of(new MockExaminerCreditIntents.Work(key, null, review, "PENDING"))));
        when(examiners.find(examiner)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(), "Examiner read must precede locks");
            return Optional.of(new ExaminerDirectory.Examiner(examiner, true, 20));
        });
        when(reviews.createPrepared(any(), any())).thenAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return new HumanReviewStore.Review(key, UUID.randomUUID(), "PENDING");
        });
    }

    @Test
    void abortFencesAConcurrentWorkerThatAlreadyReusedTheDebit() throws Exception {
        var bothConsumed = new CountDownLatch(1);
        var firstConsumed = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        var consumes = new AtomicInteger();
        var debited = new AtomicBoolean();
        when(credits.consumeMock(user, key)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            if (consumes.incrementAndGet() == 1) {
                debited.set(true);
                firstConsumed.countDown();
                await(bothConsumed);
                return true;
            }
            bothConsumed.countDown();
            await(closed);
            return false;
        });
        doThrow(new ExaminerUnavailableException(ExaminerUnavailableException.Reason.FULL))
                .when(reviews).createPrepared(any(), any());
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            debited.set(false);
            closed.countDown();
            return null;
        }).when(credits).closeMock(user, key);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> assertThrows(ExaminerUnavailableException.class, () -> recovery.reconcile(intent.id())));
            await(firstConsumed);
            var second = pool.submit(() -> recovery.reconcile(intent.id()));
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        assertEquals("CLOSED", intents.find(intent.id()).orElseThrow().status());
        assertFalse(debited.get());
        verify(store, never()).link(any(), any(), any(), any(), any());
        verify(reviews, times(1)).createPrepared(any(), any());
    }

    @Test
    void concurrentRetriesOpenOnceAndNeverRefundAnOpenedGeneration() throws Exception {
        var entered = new CountDownLatch(2);
        when(credits.consumeMock(user, key)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            entered.countDown();
            await(entered);
            return true;
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> recovery.reconcile(intent.id()));
            var second = pool.submit(() -> recovery.reconcile(intent.id()));
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        assertEquals("OPENED", intents.find(intent.id()).orElseThrow().status());
        verify(reviews, times(1)).createPrepared(any(), any());
        verify(credits, never()).closeMock(any(), any());
    }

    @Test
    void aTimedOutDebitIsReusedAfterACrashWithoutStartingANewGeneration() {
        when(credits.consumeMock(user, key)).thenThrow(new IllegalStateException("response lost")).thenReturn(false);
        assertThrows(IllegalStateException.class, () -> recovery.reconcile(intent.id()));
        assertEquals("PENDING", intents.find(intent.id()).orElseThrow().status());
        recovery.reconcile(intent.id());
        assertEquals("OPENED", intents.find(intent.id()).orElseThrow().status());
        verify(credits, times(2)).consumeMock(user, key);
        verify(credits, never()).closeMock(any(), any());
    }

    @Test
    void failedCancellationRefundStaysDurableAndRecoversWithoutALearnerSession() {
        recovery.reconcile(intent.id());
        transaction.executeWithoutResult(status -> intents.refundPending(key));
        doThrow(new IllegalStateException("Access unavailable")).doNothing().when(credits).closeMock(user, key);
        recovery.refund(intent.id());
        assertTrue(intents.refundPendingFor(intent.attemptId(), intent.skill()));
        assertTrue(intents.recoverable(100).contains(intent.id()));
        recovery.reconcile(intent.id());
        assertFalse(intents.refundPendingFor(intent.attemptId(), intent.skill()));
        assertEquals("OPENED", intents.find(intent.id()).orElseThrow().status(), "A cancelled review cannot be requested again");
        verify(credits, times(2)).closeMock(user, key);
        verify(reviews, times(1)).createPrepared(any(), any());
    }

    @Test
    void failedGenerationKeepsItsKeysAndANewRequestUsesNewKeys() {
        transaction.executeWithoutResult(status -> { intents.lock(intent.id()); intents.abort(intent.id()); });
        recovery.reconcile(intent.id());
        UUID nextKey = UUID.randomUUID();
        var next = new MockExaminerCreditIntents.Intent(UUID.randomUUID(), user, intent.attemptId(), "WRITING",
                intent.examinerId(), "PENDING");
        var previous = new ObjectMapper().createObjectNode();
        var review = new HumanReviewStore.CreateReview(nextKey, user, nextKey, "MOCK", "WRITING", "TASK_1",
                previous, "word ".repeat(60), previous, null, intent.examinerId());
        var saved = transaction.execute(status -> intents.prepare(next,
                List.of(new MockExaminerCreditIntents.Work(nextKey, null, review, "PENDING"))));
        assertEquals(next.id(), saved.id());
        assertEquals("CLOSED", intents.work(intent.id()).getFirst().status());
        assertEquals(nextKey, intents.work(next.id()).getFirst().creditKey());
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "Timed out waiting for the deterministic interleaving");
    }
}
