package com.ieltspath.assessment.infrastructure.scheduler;

import com.ieltspath.assessment.application.service.TestExaminerRecovery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="assessment.test-examiner-recovery.enabled",havingValue="true",matchIfMissing=true)
public class TestExaminerRecoveryScheduler {
    private static final Logger log=LoggerFactory.getLogger(TestExaminerRecoveryScheduler.class);
    private final TestExaminerRecovery recovery;
    public TestExaminerRecoveryScheduler(TestExaminerRecovery recovery) { this.recovery=recovery; }
    @Scheduled(fixedDelayString="${assessment.test-examiner-recovery.interval:PT1M}",
            initialDelayString="${assessment.test-examiner-recovery.interval:PT1M}")
    public void recover() {
        try { recovery.run(); }
        catch (RuntimeException error) { log.warn("Test examiner recovery will retry: errorType={}",error.getClass().getSimpleName()); }
    }
}
