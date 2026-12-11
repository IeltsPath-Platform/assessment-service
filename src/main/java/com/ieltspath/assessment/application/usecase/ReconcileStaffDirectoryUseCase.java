package com.ieltspath.assessment.application.usecase;
import com.ieltspath.assessment.application.port.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.UUID;
@Service
public class ReconcileStaffDirectoryUseCase {
    private final StaffDirectoryProjection projection;
    private final StaffDirectoryClient client;
    public ReconcileStaffDirectoryUseCase(StaffDirectoryProjection projection, StaffDirectoryClient client) {
        this.projection=projection; this.client=client;
    }
    /** The lease survives crashes; each adapter transaction ends before the remote lookup. */
    @Transactional(propagation=Propagation.NEVER)
    public void execute() {
        UUID token=UUID.randomUUID();
        var ids=projection.claim(token);
        if(ids.isEmpty()) return;
        var entries=client.lookup(ids);
        projection.reconcile(token,ids,entries,Instant.now());
    }
}
