package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.result.AttemptStructureResult;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class GetAttemptStructureUseCase {
    private final AssessmentAttemptRepository attempts;
    private final AttemptSectionRepository sections;
    private final AttemptItemRepository items;
    private final ObjectMapper json;
    private final MockExamProgress mockProgress;

    public GetAttemptStructureUseCase(AssessmentAttemptRepository attempts,
                                      AttemptSectionRepository sections,
                                      AttemptItemRepository items,
                                      ObjectMapper json, MockExamProgress mockProgress) {
        this.attempts = attempts;
        this.sections = sections;
        this.items = items;
        this.json = json;
        this.mockProgress = mockProgress;
    }

    @Transactional
    public AttemptStructureResult execute(UUID userId, UUID attemptId) {
        var attempt = attempts.findByIdAndUserId(attemptId, userId)
                .orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy lượt làm bài thi. Vui lòng kiểm tra lại."));

        // A mock exam may have run out of time since the last request: lock what is due before showing the state.
        mockProgress.advance(attempt, java.time.Instant.now());
        var attemptSections = sections.findByAttemptId(attemptId);
        Map<UUID, java.time.Instant> deadlines = attempt.getAttemptType() == com.ieltspath.assessment.domain.vo.AttemptType.MOCK
                ? mockProgress.deadlines(attemptSections) : Map.of();

        Map<UUID, List<AttemptItem>> grouped = new HashMap<>();
        items.findByAttemptId(attemptId).forEach(item ->
                grouped.computeIfAbsent(item.attemptSectionId(), ignored -> new ArrayList<>()).add(item));

        var values = attemptSections.stream()
                .map(section -> new AttemptStructureResult.Section(
                        section.id(),
                        section.contentSectionId(),
                        section.sortOrder(),
                        section.partNo(),
                        section.snapshot(),
                        grouped.getOrDefault(section.id(), List.of()).stream()
                                .map(item -> new AttemptStructureResult.Item(
                                        item.id(),
                                        item.questionVersionId(),
                                        item.sortOrder(),
                                        item.questionSnapshot(),
                                        item.knowledgeSnapshot(),
                                        answerSeconds(item.answerSnapshot())))
                                .toList(),
                        section.startedAt(),
                        section.completedAt(),
                        deadlines.get(section.id())))
                .toList();
        return new AttemptStructureResult(values, java.time.Instant.now());
    }

    /** The one thing a learner may know from the answer snapshot before submitting: the length of a spoken answer. */
    private Integer answerSeconds(String answerSnapshot) {
        return AnswerSnapshot.parse(json, answerSnapshot)
                .map(AnswerSnapshot::answerSpec)
                .filter(spec -> "SPEAKING".equals(spec.get("type")))
                .map(spec -> spec.get("durationSeconds") instanceof Number seconds && seconds.intValue() > 0
                        ? seconds.intValue() : null)
                .orElse(null);
    }
}
