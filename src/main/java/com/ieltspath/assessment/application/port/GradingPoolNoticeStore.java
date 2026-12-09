package com.ieltspath.assessment.application.port;

import java.time.Instant;
import java.util.UUID;

/** All operations participate in the transaction that writes the digest outbox event. */
public interface GradingPoolNoticeStore {
    boolean tryLock();
    boolean announcedSince(Instant start);
    boolean announced(UUID eventId);
    Counts markAndCount(Instant now, Instant overdueBefore);

    record Counts(long waiting, long fresh, long overdue) { }
}
