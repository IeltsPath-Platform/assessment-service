package com.ieltspath.assessment.infrastructure.scheduler;

import com.ieltspath.assessment.application.usecase.ResendSilentEssayGradingUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sends again the essay requests grading-service never answered. Several instances may run it: the jobs are locked per row. */
@Component
public class EssayGradingResendScheduler {
    private static final Logger log = LoggerFactory.getLogger(EssayGradingResendScheduler.class);
    private final ResendSilentEssayGradingUseCase resend;

    public EssayGradingResendScheduler(ResendSilentEssayGradingUseCase resend) { this.resend = resend; }

    @Scheduled(fixedDelayString = "${assessment.essay-grading.resend-poll-interval:PT1M}")
    public void resendSilentRequests() {
        try {
            resend.run();
        } catch (RuntimeException exception) {
            log.warn("Essay grading resend round failed: {}", exception.getClass().getSimpleName());
        }
    }
}
