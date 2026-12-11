package com.ieltspath.assessment.application.port;

import com.ieltspath.events.user.StaffDirectoryChangedV1;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface StaffDirectoryProjection {
    void apply(StaffDirectoryChangedV1 event);
    List<UUID> claim(UUID leaseToken);
    void reconcile(UUID leaseToken, List<UUID> ids, List<Entry> entries, Instant now);
    record Entry(UUID userId, String displayName, boolean deleted, long revision) {}
}
