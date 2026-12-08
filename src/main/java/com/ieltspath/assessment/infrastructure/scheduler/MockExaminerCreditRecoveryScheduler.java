package com.ieltspath.assessment.infrastructure.scheduler;

import com.ieltspath.assessment.application.port.MockExaminerCreditIntents;
import com.ieltspath.assessment.application.service.MockExaminerCreditRecovery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Multiple instances safely replay the same immutable intent; local transitions and Access closure fence stale work. */
@Component
public class MockExaminerCreditRecoveryScheduler {
    private static final Logger log = LoggerFactory.getLogger(MockExaminerCreditRecoveryScheduler.class);
    private final MockExaminerCreditIntents intents;
    private final MockExaminerCreditRecovery recovery;

    public MockExaminerCreditRecoveryScheduler(MockExaminerCreditIntents intents, MockExaminerCreditRecovery recovery) {
        this.intents = intents;
        this.recovery = recovery;
    }

    @Scheduled(fixedDelayString = "${assessment.mock.examiner-recovery-ms:30000}",
            initialDelayString = "${assessment.mock.examiner-recovery-ms:30000}")
    public void reconcile() {
        for (var id : intents.recoverable(100)) {
            try { recovery.reconcile(id); }
            catch (RuntimeException failure) {
                log.warn("Mock examiner recovery will retry: intent={}, errorType={}", id,
                        failure.getClass().getSimpleName());
            }
        }
    }
}
