package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.domain.vo.AttemptScope;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VoidMockAttemptUseCaseTest {
    private final UUID userId = UUID.randomUUID();
    private AssessmentAttemptRepository attempts;
    private VoidMockAttemptUseCase useCase;

    @BeforeEach
    void setUp() {
        attempts = mock(AssessmentAttemptRepository.class);
        useCase = new VoidMockAttemptUseCase(attempts);
    }

    @Test
    void aSubmittedMockExamIsVoidedSoItNoLongerCountsAndRepeatingItChangesNothing() {
        var attempt = attempt(AttemptType.MOCK, AttemptStatus.SUBMITTED);
        when(attempts.findByIdAndUserId(attempt.getId(), userId)).thenReturn(Optional.of(attempt));

        useCase.execute(userId, attempt.getId());
        useCase.execute(userId, attempt.getId());

        assertThat(attempt.getStatus()).isEqualTo(AttemptStatus.CANCELLED);
        verify(attempts, org.mockito.Mockito.times(2)).save(attempt);
    }

    @Test
    void anExamStillRunningOrNotAMockExamCannotBeVoided() {
        var running = attempt(AttemptType.MOCK, AttemptStatus.IN_PROGRESS);
        var practice = attempt(AttemptType.OFFICIAL_PRACTICE, AttemptStatus.SUBMITTED);
        when(attempts.findByIdAndUserId(running.getId(), userId)).thenReturn(Optional.of(running));
        when(attempts.findByIdAndUserId(practice.getId(), userId)).thenReturn(Optional.of(practice));

        assertThatThrownBy(() -> useCase.execute(userId, running.getId())).isInstanceOf(InvalidAssessmentStateException.class);
        assertThatThrownBy(() -> useCase.execute(userId, practice.getId())).isInstanceOf(InvalidAssessmentStateException.class);
    }

    @Test
    void anotherLearnersExamIsNotFound() {
        when(attempts.findByIdAndUserId(any(), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(userId, UUID.randomUUID())).isInstanceOf(AssessmentNotFoundException.class);
    }

    private AssessmentAttempt attempt(AttemptType type, AttemptStatus status) {
        Instant now = Instant.now();
        return new AssessmentAttempt(UUID.randomUUID(), userId, UUID.randomUUID(), type, AttemptMode.TIMED,
                AttemptChannel.WEB, status, now, null, null, 0, now, now, null, UUID.randomUUID(), AttemptScope.FULL,
                null, null);
    }
}