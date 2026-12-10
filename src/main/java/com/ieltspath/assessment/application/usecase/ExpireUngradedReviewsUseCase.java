package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.GradingExpiryStore;
import com.ieltspath.assessment.application.service.ExaminerAssignmentPolicy;
import com.ieltspath.assessment.application.service.MockExaminerResultService;
import com.ieltspath.assessment.domain.entity.OutboxEvent;
import com.ieltspath.assessment.domain.repository.OutboxEventRepository;
import com.ieltspath.events.assessment.GradingExpiryV1;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * What becomes of a Mentor review whose examiner never grades it and whose learner does nothing once told it is late: 48
 * hours after that notice the review is closed, which takes it out of the examiner's queue, the learner is told, and Access
 * gives the credit back. The closing and its outbox row share one transaction, so a crash neither loses nor repeats it. Only
 * reviews are covered: an exam attempt holds up a result and has no credit to give back. Handing the review to another
 * examiner clears the late notice, so the learner's choice restarts everything. Lesson/practice system pool reviews
 * instead expire from their send time without a late notice; Learning returns their point fee.
 */
@Service
public class ExpireUngradedReviewsUseCase {
    static final String AGGREGATE_TYPE = "GradingJob";

    private final GradingExpiryStore store;
    private final OutboxEventRepository outbox;
    private final ObjectMapper json;
    private final int batchSize;
    private final java.time.Duration poolExpiry;

    private final MockExaminerResultService mockResults;

    public ExpireUngradedReviewsUseCase(GradingExpiryStore store, OutboxEventRepository outbox, ObjectMapper json,
                                        MockExaminerResultService mockResults,
                                        @Value("${assessment.examiner.expiry.batch-size:100}") int batchSize,
                                        @Value("${assessment.grading-pool.expiry-hours:96}") int poolExpiryHours) {
        this.mockResults = mockResults;
        this.store = store;
        this.outbox = outbox;
        this.json = json;
        this.batchSize = batchSize;
        this.poolExpiry = java.time.Duration.ofHours(Math.max(1, poolExpiryHours));
    }

    /** @return the number of reviews closed in this batch. */
    @Transactional
    public int cancel(Instant now) {
        var jobs = new java.util.ArrayList<>(store.claimToCancel(now.minus(ExaminerAssignmentPolicy.EXPIRES_AFTER_NOTICE), batchSize));
        jobs.addAll(store.claimPoolToCancel(now.minus(poolExpiry), batchSize));
        if (jobs.isEmpty()) return 0;
        store.cancel(jobs.stream().map(GradingExpiryStore.ExpiringJob::id).toList(), now);
        jobs.forEach(job -> record(job, now));
        // A mock exam's Writing may have one essay graded already: with the other closed, its band is now final.
        mockResults.onJobsClosed(jobs.stream().map(GradingExpiryStore.ExpiringJob::id).toList());
        return jobs.size();
    }

    private void record(GradingExpiryStore.ExpiringJob job, Instant now) {
        UUID eventId = UUID.randomUUID();
        var event = new GradingExpiryV1(eventId, GradingExpiryV1.EVENT_TYPE, now, job.learnerId(), job.examinerId(),
                job.id(), job.submissionId(), job.skill());
        outbox.save(OutboxEvent.pending(eventId, AGGREGATE_TYPE, job.id().toString(), GradingExpiryV1.EVENT_TYPE,
                toJson(event), now));
    }

    private String toJson(GradingExpiryV1 event) {
        try {
            return json.writeValueAsString(event);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("The expiry notice cannot be written", failure);
        }
    }
}
