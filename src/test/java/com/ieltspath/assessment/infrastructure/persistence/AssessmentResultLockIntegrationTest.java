package com.ieltspath.assessment.infrastructure.persistence;

import com.ieltspath.assessment.infrastructure.persistence.adapter.AssessmentResultRepositoryAdapter;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The result lock of an attempt holds even before the attempt has a result, and only for that attempt. */
@Testcontainers(disabledWithoutDocker = true)
class AssessmentResultLockIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15-alpine");
    static AssessmentResultRepositoryAdapter results;
    static TransactionTemplate transaction;

    @BeforeAll static void setup() {
        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        results = new AssessmentResultRepositoryAdapter(null, null, new JdbcTemplate(source));
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    @Test void aSecondWriterWaitsUntilTheFirstCommitsAndAnotherAttemptDoesNotWait() throws Exception {
        UUID attempt = UUID.randomUUID();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> transaction.executeWithoutResult(status -> {
            results.lockForAttempt(attempt);
            held.countDown();
            await(release);
        }));
        assertTrue(held.await(10, TimeUnit.SECONDS));

        CompletableFuture<Void> second = CompletableFuture.runAsync(() ->
                transaction.executeWithoutResult(status -> results.lockForAttempt(attempt)));
        CompletableFuture<Void> other = CompletableFuture.runAsync(() ->
                transaction.executeWithoutResult(status -> results.lockForAttempt(UUID.randomUUID())));

        other.get(10, TimeUnit.SECONDS);
        Thread.sleep(300);
        assertFalse(second.isDone(), "the same attempt waits while the first transaction holds the lock");

        release.countDown();
        first.get(10, TimeUnit.SECONDS);
        second.get(10, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
