package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.EssayGradingStore;
import com.ieltspath.assessment.application.port.EssayGradingStore.Ungraded;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Sends the essays of an attempt to be graded: to grading-service, one request per essay, or to Learning, one request for
 * all of them, while {@code assessment.grading-service.writing-enabled} is off. An essay the grader cannot use is moved
 * on at once.
 */
@Component
public class EssayGradingDelegation {
    private final EssayGradingStore store;
    private final ObjectMapper json;
    private final EssayGradingHandOver handOver;
    private final boolean throughGradingService;

    public EssayGradingDelegation(EssayGradingStore store, ObjectMapper json, EssayGradingHandOver handOver,
                                  @Value("${assessment.grading-service.writing-enabled:false}")
                                  boolean throughGradingService) {
        this.store = store;
        this.json = json;
        this.handOver = handOver;
        this.throughGradingService = throughGradingService;
    }

    /**
     * Call after the essay jobs are queued. An essay without a stem, a task, or the chart facts of a Task 1, or longer
     * than grading-service takes, cannot be graded, so it goes straight to the rule for essays nobody graded, and the attempt is completed after the commit
     * when that leaves nothing waiting.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void delegate(AssessmentAttempt attempt) {
        List<EssayGradingRequestedV1.Item> items = new ArrayList<>();
        List<Ungraded> unusable = new ArrayList<>();
        for (var essay : store.queued(attempt.getId(), attempt.getUserId())) {
            var item = item(essay);
            if (item != null && (!throughGradingService || WritingGradingContract.accepts(item))) items.add(item);
            else unusable.add(new Ungraded(essay.jobId(), attempt.getUserId(), attempt.getId(), essay.attemptItemId(),
                    essay.submissionId(), "INVALID_PROMPT"));
        }
        Instant now = Instant.now();
        if (!unusable.isEmpty()) {
            store.startWithoutRequest(unusable.stream().map(Ungraded::jobId).toList(), now);
            unusable.forEach(handOver::handOver);
        }
        if (items.isEmpty()) {
            if (!unusable.isEmpty()) handOver.completeAttemptAfterCommit(attempt.getId());
            return;
        }
        if (throughGradingService) {
            // A mock exam's essays are part of what the learner paid for, so the daily allowance does not apply.
            boolean counted = attempt.getAttemptType() != AttemptType.MOCK;
            items.forEach(item -> store.delegate(WritingGradingContract.toRequest(attempt.getId(), attempt.getUserId(),
                    item, counted, now), now));
            return;
        }
        store.delegate(new EssayGradingRequestedV1(UUID.randomUUID(),
                EssayGradingRequestedV1.EVENT_TYPE, now, EssayGradingRequestedV1.SOURCE,
                new EssayGradingRequestedV1.Data(attempt.getId(), attempt.getUserId(), items)), now);
    }

    private EssayGradingRequestedV1.Item item(EssayGradingStore.Essay essay) {
        try {
            JsonNode question = json.readTree(essay.questionSnapshot());
            JsonNode spec = json.readTree(essay.answerSnapshot()).path("answerSpec");
            String stem = question.path("stem").asText(null);
            String task = spec.path("task").asText(null);
            String chartFacts = spec.path("chartFacts").asText(null);
            if (stem == null || task == null || "TASK_1".equals(task) && (chartFacts == null || chartFacts.isBlank())) {
                return null;
            }
            return new EssayGradingRequestedV1.Item(essay.attemptItemId(), essay.questionVersionId(), stem,
                    task, spec.path("minWords").isNumber() ? spec.get("minWords").asInt() : null,
                    spec.path("passBand").isNumber() ? new BigDecimal(spec.get("passBand").asText()) : null,
                    chartFacts, essay.knowledgePointIds(), essay.text());
        } catch (Exception unreadable) {
            return null;
        }
    }
}
