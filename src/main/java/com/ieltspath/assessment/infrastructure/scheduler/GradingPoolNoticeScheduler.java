package com.ieltspath.assessment.infrastructure.scheduler;

import com.ieltspath.assessment.application.usecase.AnnounceGradingPoolUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
@ConditionalOnProperty(name = "assessment.examiner.pool-notice.enabled", havingValue = "true", matchIfMissing = true)
public class GradingPoolNoticeScheduler {
    private static final Logger log = LoggerFactory.getLogger(GradingPoolNoticeScheduler.class);
    private final AnnounceGradingPoolUseCase announce;

    public GradingPoolNoticeScheduler(AnnounceGradingPoolUseCase announce) { this.announce = announce; }

    @Scheduled(cron = "${assessment.examiner.pool-notice.cron:0 0 * * * *}", zone = "Asia/Ho_Chi_Minh")
    public void run() {
        try {
            announce.execute(Instant.now());
        } catch (RuntimeException failure) {
            log.warn("Grading pool digest postponed errorType={}", failure.getClass().getSimpleName());
        }
    }
}
