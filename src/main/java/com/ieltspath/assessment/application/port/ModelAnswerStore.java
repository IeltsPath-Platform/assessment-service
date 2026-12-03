package com.ieltspath.assessment.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The audio files examiners recorded as model answers, kept so each one can be deleted when its retention ends. */
public interface ModelAnswerStore {
    void record(UUID examinerId, String objectKey);

    /** Files uploaded before {@code cutoff} that are not deleted yet, oldest first. */
    List<Expired> findExpired(Instant cutoff, int limit);

    void markDeleted(UUID id, Instant deletedAt);

    record Expired(UUID id, UUID examinerId, String objectKey) { }
}
