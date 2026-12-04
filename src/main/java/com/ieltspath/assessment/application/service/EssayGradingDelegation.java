package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.EssayGradingStore;
import com.ieltspath.assessment.application.port.EssayGradingStore.Ungraded;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Asks Learning to grade the essays of an attempt; an essay whose prompt Learning cannot use is moved on at once. */
@Component
public class EssayGradingDelegation {
    private final EssayGradingStore store;
    private final ObjectMapper json;
    private final EssayGradingHandOver handOver;

    public EssayGradingDelegation(EssayGradingStore store, ObjectMapper json, EssayGradingHandOver handOver) {
        this.store = store;
        this.json = json;
        this.handOver = handOver;
    }

    /**
     * Call after the essay jobs are queued. An essay without a stem, a task, or the chart facts of a Task 1 cannot be
     * graded, so it goes straight to the rule for essays nobody graded, and the attempt is completed after the commit
     * when that leaves nothing waiting.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void delegate(AssessmentAttempt attempt) {
        List<EssayGradingRequestedV1.Item> items = new ArrayList<>();
        List<Ungraded> unusable = new ArrayList<>();
        for (var essay : store.queued(attempt.getId(), attempt.getUserId())) {
            var item = item(essay);
            if (item != null) items.add(item);
            else unusable.add(new Ungraded(essay.jobId(), attempt.getUserId(), attempt.getId(), essay.attemptItemId(),
                    essay.submissionId(), "INVALID_PROMPT"));
        }
        Instant now = Instant.now();
        if (!unusable.isEmpty()) {
            store.startWithoutLearning(unusable.stream().map(Ungraded::jobId).toList(), now);
            unusable.forEach(handOver::handOver);
        }
        if (items.isEmpty()) {
            if (!unusable.isEmpty()) handOver.completeAttemptAfterCommit(attempt.getId());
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
