package com.ieltspath.assessment.application.usecase;

import com.ieltspath.events.assessment.AssessmentCompletedV2;

import com.ieltspath.assessment.application.event.AssessmentCompletedEventFactory;
import com.ieltspath.assessment.application.port.GateEssayJobStore;

import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AssessmentResult;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.entity.ItemResult;
import com.ieltspath.assessment.domain.entity.OutboxEvent;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.assessment.domain.repository.AssessmentResultRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemKnowledgePointRepository;
import com.ieltspath.assessment.domain.repository.ErrorAnalysisItemRepository;
import com.ieltspath.assessment.domain.repository.ItemResultKnowledgeJudgmentRepository;
import com.ieltspath.assessment.domain.repository.OutboxEventRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Makes a fully graded result version COMPLETED and records its AssessmentCompleted.v2 outbox row. It joins the
 * caller's transaction, so the event exists if and only if the completed result exists. Used by both the grader's
 * finalize and the auto-grader at submit.
 */
@Component
public class AssessmentResultCompleter {
    public static final String AGGREGATE_TYPE = "AssessmentResult";

    private final AssessmentResultRepository results;
    private final AttemptItemKnowledgePointRepository knowledgeSnapshot;
    private final ItemResultKnowledgeJudgmentRepository judgments;
    private final ErrorAnalysisItemRepository errors;
    private final OutboxEventRepository outbox;
    private final AssessmentCompletedEventFactory events;
    private final GateEssayJobStore essayJobs;
    private final com.fasterxml.jackson.databind.ObjectMapper json;

    public AssessmentResultCompleter(AssessmentResultRepository results,
                                     AttemptItemKnowledgePointRepository knowledgeSnapshot,
                                     ItemResultKnowledgeJudgmentRepository judgments,
                                     ErrorAnalysisItemRepository errors,
                                     OutboxEventRepository outbox,
                                     AssessmentCompletedEventFactory events, GateEssayJobStore essayJobs,
                                     com.fasterxml.jackson.databind.ObjectMapper json) {
        this.results = results;
        this.knowledgeSnapshot = knowledgeSnapshot;
        this.judgments = judgments;
        this.errors = errors;
        this.outbox = outbox;
        this.events = events;
        this.essayJobs = essayJobs;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public AssessmentResult complete(AssessmentAttempt attempt, AssessmentResult result, List<AttemptItem> items,
                                     List<ItemResult> graded) {
        return complete(attempt, result, items, graded, Set.of(), null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public AssessmentResult complete(AssessmentAttempt attempt, AssessmentResult result, List<AttemptItem> items,
                                     List<ItemResult> graded, Set<UUID> pendingItems, Instant completedAt) {
        return complete(attempt, result, items, graded, pendingItems, completedAt, false);
    }

    /** @param awaitingExaminer a placement result whose skill an examiner still grades; the event marks it partial */
    @Transactional(propagation = Propagation.MANDATORY)
    public AssessmentResult complete(AssessmentAttempt attempt, AssessmentResult result, List<AttemptItem> items,
                                     List<ItemResult> graded, Set<UUID> pendingItems, Instant completedAt,
                                     boolean awaitingExaminer) {
        requireFullyGraded(result, items, graded, pendingItems);
        // Match PostgreSQL's precision so later versions retain the exact timestamp announced in version one.
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        AssessmentResult completed = results.save(result.complete(completedAt == null ? now : completedAt));

        List<UUID> itemIds = items.stream().map(AttemptItem::id).toList();
        List<UUID> itemResultIds = graded.stream().map(ItemResult::id).toList();
        UUID eventId = UUID.randomUUID();
        var event = events.create(eventId, now, attempt, completed, items, graded,
                knowledgeSnapshot.findByAttemptItemIds(itemIds), judgments.findByItemResultIds(itemResultIds),
                errors.findByResultId(completed.id()), pendingItems, awaitingExaminer, essayJobs.itemsSentToAi(itemIds));
        outbox.save(OutboxEvent.pending(eventId, AGGREGATE_TYPE, completed.id().toString(),
                AssessmentCompletedV2.EVENT_TYPE, events.toJson(event), now));
        return completed;
    }

    private void requireFullyGraded(AssessmentResult result, List<AttemptItem> items, List<ItemResult> graded,
                                    Set<UUID> pendingItems) {
        if (items.isEmpty()) {
            throw new InvalidAssessmentStateException("Không thể hoàn tất kết quả khi bài thi chưa có câu hỏi nào.");
        }
        Map<UUID, ItemResult> byItem = graded.stream()
                .collect(Collectors.toMap(ItemResult::attemptItemId, Function.identity()));
        Set<UUID> known = items.stream().map(AttemptItem::id).collect(Collectors.toSet());
        if (!known.containsAll(pendingItems) || (!result.partial() && !pendingItems.isEmpty())) {
            throw new InvalidAssessmentStateException("Chỉ kết quả tạm mới được có bài viết đang chờ chấm.");
        }
        for (AttemptItem item : items) {
            ItemResult itemResult = byItem.get(item.id());
            if (pendingItems.contains(item.id())) {
                if (itemResult != null || !AnswerSnapshot.parse(json, item.answerSnapshot()).map(AnswerSnapshot::gradableEssay).orElse(false)) {
                    throw new InvalidAssessmentStateException("Chỉ được bỏ qua bài viết đang chờ giáo viên chấm.");
                }
                continue;
            }
            if (itemResult == null) {
                throw new InvalidAssessmentStateException("Tất cả câu hỏi trong bài thi phải được chấm trước khi hoàn tất kết quả.");
            }
            if (itemResult.score() == null || itemResult.maxScore() == null) {
                throw new InvalidAssessmentStateException("Mỗi câu đã chấm phải ghi nhận đầy đủ điểm đạt được và điểm tối đa.");
            }
        }
    }
}
