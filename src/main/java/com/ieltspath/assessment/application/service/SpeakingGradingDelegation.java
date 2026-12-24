package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore.RecordingItem;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.events.assessment.SpeakingGradingRequestedV1;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Sends the Speaking of an attempt to be graded: to grading-service, or to Learning while
 * {@code assessment.grading-service.speaking-enabled} is off. Either way the grade must arrive before the deadline.
 */
@Component
public class SpeakingGradingDelegation {
    private final PlacementSpeakingGradeStore store;
    private final boolean throughGradingService;

    public SpeakingGradingDelegation(PlacementSpeakingGradeStore store,
                                     @Value("${assessment.grading-service.speaking-enabled:false}")
                                     boolean throughGradingService) {
        this.store = store;
        this.throughGradingService = throughGradingService;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void delegate(AssessmentAttempt attempt, List<RecordingItem> recordings, Duration timeout) {
        Instant now = Instant.now();
        if (throughGradingService) {
            store.enqueue(SpeakingGradeContract.toRequest(attempt.getId(), attempt.getUserId(), recordings, now),
                    now.plus(timeout));
            return;
        }
        var items = recordings.stream().map(item -> new SpeakingGradingRequestedV1.Item(item.attemptItemId(),
                item.partNo(), item.questionNo(), item.question(), item.objectKey())).toList();
        store.enqueue(new SpeakingGradingRequestedV1(UUID.randomUUID(), SpeakingGradingRequestedV1.EVENT_TYPE, now,
                SpeakingGradingRequestedV1.SOURCE, new SpeakingGradingRequestedV1.Data(attempt.getId(),
                attempt.getUserId(), items)), now.plus(timeout));
    }
}
