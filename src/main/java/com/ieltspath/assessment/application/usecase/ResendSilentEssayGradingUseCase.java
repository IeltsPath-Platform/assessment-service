package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.EssayGradingStore;
import com.ieltspath.assessment.application.service.EssayGradingHandOver;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Looks after essays that never got an answer: after {@code stuck-after} the request is sent again, up to
 * {@code resend-limit} times, and once those are used the essay is moved on like one that could not be graded.
 */
@Service
public class ResendSilentEssayGradingUseCase {
    private final EssayGradingStore store;
    private final EssayGradingHandOver handOver;
    private final Duration stuckAfter;
    private final int maxSends;
    private final Clock clock = Clock.systemUTC();

    public ResendSilentEssayGradingUseCase(EssayGradingStore store, EssayGradingHandOver handOver,
                                           @Value("${assessment.essay-grading.stuck-after:PT10M}") Duration stuckAfter,
                                           @Value("${assessment.essay-grading.resend-limit:2}") int resendLimit) {
        this.store = store;
        this.handOver = handOver;
        this.stuckAfter = stuckAfter;
        // The first send is not a resend.
        this.maxSends = Math.max(0, resendLimit) + 1;
    }

    /** @return how many requests were sent again plus how many essays were moved on. */
    @Transactional
    public int run() {
        Instant now = clock.instant();
        Instant before = now.minus(stuckAfter);
        int sent = store.resendSilent(before, maxSends, now);
        List<EssayGradingStore.Ungraded> exhausted = store.exhausted(before, maxSends);
        exhausted.forEach(handOver::handOver);
        exhausted.stream().map(EssayGradingStore.Ungraded::attemptId).distinct()
                .forEach(handOver::completeAttemptIfGraded);
        return sent + exhausted.size();
    }
}
