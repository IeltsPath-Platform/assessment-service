package com.ieltspath.assessment.application.port;

import com.ieltspath.events.assessment.SpeakingGradingCompletedV1;
import com.ieltspath.events.assessment.SpeakingGradingRequestedV1;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Persistence boundary for asynchronous placement Speaking grades. */
public interface PlacementSpeakingGradeStore {
    record RecordingItem(UUID attemptItemId, int partNo, int questionNo, String question, String objectKey, UUID submissionId) {
        public RecordingItem(UUID attemptItemId, int partNo, int questionNo, String question, String objectKey) {
            this(attemptItemId, partNo, questionNo, question, objectKey, null);
        }
    }
    record Grade(String status, Double band, String feedback, String rubricCode, Integer rubricVersion,
                 String failureCode) { }

    List<RecordingItem> recordings(UUID attemptId, UUID userId);
    /** Queues the request to Learning and waits for its grade until the deadline; needs a transaction. */
    void enqueue(SpeakingGradingRequestedV1 event, Instant deadline);
    /** The same with a request to grading-service. */
    void enqueue(SpeakingGradeRequestedV1 event, Instant deadline);
    boolean complete(SpeakingGradingCompletedV1 event);
    Optional<Grade> find(UUID attemptId);
    /** Attempts whose Speaking grade is still pending past its deadline, oldest deadline first. Takes no lock. */
    List<UUID> expiredPending(Instant now, int limit);
    /**
     * Marks one overdue pending grade as timed out, unless another instance holds or has already settled it.
     * @return true when this call made the change, so the caller should let grading finalize
     */
    boolean failExpired(UUID attemptId, Instant now);
}
