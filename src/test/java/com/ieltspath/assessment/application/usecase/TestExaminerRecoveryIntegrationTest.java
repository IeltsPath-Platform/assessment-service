package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.service.TestExaminerRecovery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class TestExaminerRecoveryIntegrationTest extends ExaminerIntegrationSupport {
    @Autowired TestExaminerRecovery recovery;
    @MockitoSpyBean GateResultAssembler assembler;

    @BeforeEach
    void closeJobsLeftByOtherTests() {
        jdbc.update("UPDATE grading_jobs SET status='CANCELLED' WHERE grading_mode='HUMAN' AND submission_id IS NOT NULL");
    }

    @Test
    void aFailedConversionRollsBackOnlyItsOwnWritesAndLogsNoContent(CapturedOutput output) {
        UUID first = courseEssay(), broken = courseEssay(), last = courseEssay();
        UUID firstJob = unchosenHumanJob(first), brokenJob = unchosenHumanJob(broken), lastJob = unchosenHumanJob(last);
        order(firstJob, 1); order(brokenJob, 2); order(lastJob, 3);
        var rolledBackReview = new AtomicReference<UUID>();
        doAnswer(call -> {
            assertEquals("CANCELLED", status(brokenJob));
            rolledBackReview.set(jdbc.queryForObject("SELECT review_submission_id FROM test_examiner_reviews WHERE attempt_id=?", UUID.class, broken));
            throw new IllegalStateException("Private learner response must not appear in logs");
        }).when(assembler).completeIfGraded(broken);

        assertEquals(2, recovery.run());

        assertEquals("CANCELLED", status(firstJob));
        assertEquals("QUEUED", status(brokenJob));
        assertEquals("CANCELLED", status(lastJob));
        assertEquals(1, reviewCount(first));
        assertEquals(0, reviewCount(broken));
        assertEquals(1, reviewCount(last));
        assertNotNull(rolledBackReview.get());
        assertEquals(0, count("SELECT count(*) FROM human_review_submissions WHERE id=?", rolledBackReview.get()));
        assertEquals(0, count("SELECT count(*) FROM grading_jobs WHERE human_review_submission_id=?", rolledBackReview.get()));
        assertTrue(output.getOut().contains("jobId=" + brokenJob + ", errorType=IllegalStateException"));
        assertFalse(output.getAll().contains("Private learner response"));
        doCallRealMethod().when(assembler).completeIfGraded(broken);
        assertEquals(1, recovery.run());
        assertEquals(0, recovery.run());
        assertEquals(1, reviewCount(broken));
    }

    @Test
    void anotherWorkerSkipsTheLockedJobAndCommitsTheNextOne() throws Exception {
        UUID first = courseEssay(), second = courseEssay();
        UUID firstJob = unchosenHumanJob(first), secondJob = unchosenHumanJob(second);
        order(firstJob, 1); order(secondJob, 2);
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            held.countDown();
            assertTrue(release.await(15, TimeUnit.SECONDS));
            return call.callRealMethod();
        }).when(assembler).completeIfGraded(first);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(recovery::run);
            try {
                assertTrue(held.await(10, TimeUnit.SECONDS));
                var two = workers.submit(recovery::run);
                assertEquals(1, two.get(10, TimeUnit.SECONDS));
                assertFalse(one.isDone());
                assertEquals(0, reviewCount(first));
                assertEquals(1, reviewCount(second));
            } finally {
                release.countDown();
            }
            assertEquals(1, one.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, reviewCount(first));
        assertEquals(1, reviewCount(second));
        assertEquals(0, recovery.run());
    }

    @Test
    void conversionsCommitEvenWhenAnOuterCallerRollsBack() {
        UUID attempt = courseEssay();
        UUID job = unchosenHumanJob(attempt);
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            assertEquals(1, recovery.run());
            tx.setRollbackOnly();
        });
        assertEquals("CANCELLED", status(job));
        assertEquals(1, reviewCount(attempt));
    }

    private void order(UUID job, int seconds) {
        jdbc.update("UPDATE grading_jobs SET created_at=TIMESTAMPTZ '2026-01-01 00:00:00Z' + (? * INTERVAL '1 second') WHERE id=?", seconds, job);
    }
    private String status(UUID job) {
        return jdbc.queryForObject("SELECT status FROM grading_jobs WHERE id=?", String.class, job);
    }
    private int reviewCount(UUID attempt) {
        return count("SELECT count(*) FROM test_examiner_reviews WHERE attempt_id=?", attempt);
    }
}
