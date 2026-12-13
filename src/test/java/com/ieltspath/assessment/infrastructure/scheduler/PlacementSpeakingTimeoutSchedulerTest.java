package com.ieltspath.assessment.infrastructure.scheduler;

import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.service.AttemptGradingRouter;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PlacementSpeakingTimeoutSchedulerTest {
    private final PlacementSpeakingGradeStore grades = mock(PlacementSpeakingGradeStore.class);
    private final AttemptGradingRouter grading = mock(AttemptGradingRouter.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final PlacementSpeakingTimeoutScheduler scheduler =
            new PlacementSpeakingTimeoutScheduler(grades, grading, transactions);

    PlacementSpeakingTimeoutSchedulerTest() {
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenAnswer(call -> new SimpleTransactionStatus());
    }

    @Test
    void oneAttemptThatCannotBeFinalizedRollsBackAloneAndTheOthersAreStillProcessed() {
        UUID broken = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        when(grades.expiredPending(any(), eq(50))).thenReturn(List.of(broken, next));
        when(grades.failExpired(eq(broken), any())).thenReturn(true);
        when(grades.failExpired(eq(next), any())).thenReturn(true);
        doThrow(new IllegalStateException("boom")).when(grading).completeIfGraded(broken);

        scheduler.expire();

        verify(grading).completeIfGraded(next);
        // Each attempt had its own transaction: the broken one rolled back, the other committed.
        verify(transactions, times(2)).getTransaction(any(TransactionDefinition.class));
        verify(transactions, times(1)).rollback(any());
        verify(transactions, times(1)).commit(any());
    }

    @Test
    void anAttemptAnotherInstanceAlreadySettledIsLeftAlone() {
        UUID taken = UUID.randomUUID();
        when(grades.expiredPending(any(), eq(50))).thenReturn(List.of(taken));
        when(grades.failExpired(eq(taken), any())).thenReturn(false);

        scheduler.expire();

        verifyNoInteractions(grading);
    }

    @Test
    void nothingOverdueDoesNothing() {
        when(grades.expiredPending(any(), eq(50))).thenReturn(List.of());

        scheduler.expire();

        verify(grades, never()).failExpired(any(), any());
        assertEquals(0, mockingDetails(transactions).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("getTransaction")).count());
    }
}
