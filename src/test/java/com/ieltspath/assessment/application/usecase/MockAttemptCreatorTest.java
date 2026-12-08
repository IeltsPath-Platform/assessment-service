package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.MockAttemptStarts;
import com.ieltspath.assessment.application.port.PlacementAttemptLock;
import com.ieltspath.assessment.application.result.AssessmentAttemptResult;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.MockLimitReachedException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.domain.vo.AttemptScope;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MockAttemptCreatorTest {
    private final UUID userId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private AssessmentAttemptRepository attempts;
    private MockAttemptStarts starts;
    private AttemptCreator creator;
    private MockExamProgress progress;
    private MockAttemptCreator mockCreator;
    private ContentPackageProvider.PackageVersion version;

    @BeforeEach
    void setUp() {
        attempts = mock(AssessmentAttemptRepository.class);
        starts = mock(MockAttemptStarts.class);
        creator = mock(AttemptCreator.class);
        progress = mock(MockExamProgress.class);
        mockCreator = new MockAttemptCreator(attempts, starts, mock(PlacementAttemptLock.class), creator, progress, 1, 3);
        version = new ContentPackageProvider.PackageVersion(UUID.randomUUID(), UUID.randomUUID(), "MOCK_TEST", List.of(),
                null, null);
    }

    @Test
    void aRepeatedRequestReturnsTheAttemptItOpenedAndOpensNothing() {
        var opened = attempt(AttemptStatus.IN_PROGRESS);
        when(starts.findAttemptId(requestId, userId)).thenReturn(Optional.of(opened.getId()));
        when(attempts.findById(opened.getId())).thenReturn(Optional.of(opened));

        var started = mockCreator.create(userId, requestId, version, List.of(), false);

        assertThat(started.outcome()).isEqualTo(MockAttemptCreator.Outcome.REPLAYED);
        assertThat(started.attempt().id()).isEqualTo(opened.getId());
        verify(creator, never()).create(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aRequestIdUsedByAnotherLearnerIsRefused() {
        when(starts.usedByAnotherLearner(requestId, userId)).thenReturn(true);

        assertThatThrownBy(() -> mockCreator.create(userId, requestId, version, List.of(), false))
                .isInstanceOf(AssessmentNotFoundException.class);
    }

    @Test
    void anExamAlreadyOpenIsReturnedInsteadOfOpeningASecond() {
        var open = attempt(AttemptStatus.IN_PROGRESS);
        when(attempts.findRunningMockAttempt(userId)).thenReturn(Optional.of(open));

        var started = mockCreator.create(userId, requestId, version, List.of(), true);

        assertThat(started.outcome()).isEqualTo(MockAttemptCreator.Outcome.ALREADY_OPEN);
        assertThat(started.attempt().id()).isEqualTo(open.getId());
        verify(starts, never()).record(any(), any(), any());
    }

    @Test
    void anExamNobodyFinishedIsClosedFirstSoItDoesNotBlockTheNextOne() {
        var abandoned = attempt(AttemptStatus.IN_PROGRESS);
        when(attempts.findRunningMockAttempt(userId)).thenReturn(Optional.of(abandoned));
        when(progress.advance(eq(abandoned), any(Instant.class))).thenAnswer(call -> {
            abandoned.submit(Instant.now());
            return true;
        });
        var fresh = attempt(AttemptStatus.IN_PROGRESS);
        opens(fresh);

        var started = mockCreator.create(userId, requestId, version, List.of(), true);

        assertThat(started.outcome()).isEqualTo(MockAttemptCreator.Outcome.CREATED);
        assertThat(started.attempt().id()).isEqualTo(fresh.getId());
    }

    @Test
    void theLimitOfTheLastDayStopsANewStartAndTheLimitDependsOnPremium() {
        when(attempts.countMockAttemptsSince(eq(userId), any(Instant.class))).thenReturn(1L);

        assertThatThrownBy(() -> mockCreator.create(userId, requestId, version, List.of(), false))
                .isInstanceOf(MockLimitReachedException.class);
        verify(creator, never()).create(any(), any(), any(), any(), any(), any(), any(), any());

        var fresh = attempt(AttemptStatus.IN_PROGRESS);
        opens(fresh);
        assertThat(mockCreator.create(userId, requestId, version, List.of(), true).outcome())
                .isEqualTo(MockAttemptCreator.Outcome.CREATED);
    }

    @Test
    void aNewExamIsOpenedAndRememberedUnderItsRequest() {
        var fresh = attempt(AttemptStatus.IN_PROGRESS);
        opens(fresh);

        var started = mockCreator.create(userId, requestId, version, List.of(), false);

        assertThat(started.outcome()).isEqualTo(MockAttemptCreator.Outcome.CREATED);
        verify(progress).begin(fresh);
        verify(starts).record(requestId, userId, fresh.getId());
    }

    private void opens(AssessmentAttempt fresh) {
        when(creator.create(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(AssessmentAttemptResult.from(fresh));
        when(attempts.findById(fresh.getId())).thenReturn(Optional.of(fresh));
    }

    private AssessmentAttempt attempt(AttemptStatus status) {
        Instant now = Instant.now();
        return new AssessmentAttempt(UUID.randomUUID(), userId, UUID.randomUUID(), AttemptType.MOCK, AttemptMode.TIMED,
                AttemptChannel.WEB, status, now, null, null, 0, now, now, null, UUID.randomUUID(), AttemptScope.FULL,
                null, null);
    }

    @Test
    void checkingNamesTheOpenExamOrRefusesAReachedLimitAndStartsNothing() {
        var open = attempt(AttemptStatus.IN_PROGRESS);
        when(attempts.findRunningMockAttempt(userId)).thenReturn(Optional.of(open));
        assertThat(mockCreator.check(userId, false).openAttemptId()).isEqualTo(open.getId());

        when(attempts.findRunningMockAttempt(userId)).thenReturn(Optional.empty());
        assertThat(mockCreator.check(userId, false).openAttemptId()).isNull();

        when(attempts.countMockAttemptsSince(eq(userId), any(Instant.class))).thenReturn(1L);
        assertThatThrownBy(() -> mockCreator.check(userId, false)).isInstanceOf(MockLimitReachedException.class);
        assertThat(mockCreator.check(userId, true).openAttemptId()).isNull();
        verify(creator, never()).create(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void theAllowanceCountsWhatIsLeftAndNamesNoReturnTimeWhileASlotIsFree() {
        when(attempts.countMockAttemptsSince(eq(userId), any(Instant.class))).thenReturn(2L);

        var premium = mockCreator.allowance(userId, true);

        assertThat(premium.limit()).isEqualTo(3);
        assertThat(premium.used()).isEqualTo(2);
        assertThat(premium.left()).isEqualTo(1);
        assertThat(premium.nextAt()).isNull();
        verify(attempts, never()).earliestMockAttemptSince(any(), any());
    }

    @Test
    void whenTheLimitIsUsedTheSlotComesBackADayAfterTheOldestAttempt() {
        Instant oldest = Instant.now().minusSeconds(3_600);
        when(attempts.countMockAttemptsSince(eq(userId), any(Instant.class))).thenReturn(1L);
        when(attempts.earliestMockAttemptSince(eq(userId), any(Instant.class))).thenReturn(Optional.of(oldest));

        var free = mockCreator.allowance(userId, false);

        assertThat(free.limit()).isEqualTo(1);
        assertThat(free.left()).isZero();
        assertThat(free.nextAt()).isEqualTo(oldest.plusSeconds(86_400));
    }
}