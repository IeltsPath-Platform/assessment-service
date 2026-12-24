package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore.RecordingItem;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Sends the Speaking of an attempt to grading-service. The grade must arrive before the deadline. */
@Component
public class SpeakingGradingDelegation {
    private final PlacementSpeakingGradeStore store;

    public SpeakingGradingDelegation(PlacementSpeakingGradeStore store) {
        this.store = store;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void delegate(AssessmentAttempt attempt, List<RecordingItem> recordings, Duration timeout) {
        Instant now = Instant.now();
        store.enqueue(SpeakingGradeContract.toRequest(attempt.getId(), attempt.getUserId(), recordings, now),
                now.plus(timeout));
    }
}
