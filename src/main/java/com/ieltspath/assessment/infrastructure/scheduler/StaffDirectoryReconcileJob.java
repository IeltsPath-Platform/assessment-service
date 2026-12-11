package com.ieltspath.assessment.infrastructure.scheduler;
import com.ieltspath.assessment.application.usecase.ReconcileStaffDirectoryUseCase;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
@Component
@ConditionalOnProperty(name="assessment.staff-directory.reconcile-enabled",havingValue="true",matchIfMissing=true)
public class StaffDirectoryReconcileJob {
    private final ReconcileStaffDirectoryUseCase reconcile;
    public StaffDirectoryReconcileJob(ReconcileStaffDirectoryUseCase reconcile) { this.reconcile=reconcile; }
    @Scheduled(fixedDelayString="${assessment.staff-directory.reconcile-delay-ms:30000}",initialDelayString="${assessment.staff-directory.reconcile-initial-delay-ms:30000}")
    public void run() {
        try { reconcile.execute(); }
        catch(RuntimeException failure) { org.slf4j.LoggerFactory.getLogger(getClass()).warn("Staff directory reconciliation deferred: {}",failure.getClass().getSimpleName()); }
    }
}
