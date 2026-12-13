package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.exception.ContentUnavailableException;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.result.AttemptStructureResult;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.ieltspath.assessment.domain.exception.AttemptNotRebuildableException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class GetAttemptStructureUseCase {
    private static final Logger log = LoggerFactory.getLogger(GetAttemptStructureUseCase.class);

    private final AssessmentAttemptRepository attempts;
    private final AttemptSectionRepository sections;
    private final AttemptItemRepository items;
    private final ObjectMapper json;
    private final MockExamProgress mockProgress;
    private final ContentPackageProvider content;
    private final TransactionTemplate transaction;

    public GetAttemptStructureUseCase(AssessmentAttemptRepository attempts,
                                      AttemptSectionRepository sections,
                                      AttemptItemRepository items,
                                      ObjectMapper json, MockExamProgress mockProgress,
                                      ContentPackageProvider content, PlatformTransactionManager transactionManager) {
        this.attempts = attempts;
        this.sections = sections;
        this.items = items;
        this.json = json;
        this.mockProgress = mockProgress;
        this.content = content;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    private record Stored(UUID packageVersionId, AttemptStructureResult structure, boolean submittedPractice) {}

    /**
     * The attempt is read first; Content is asked after the transaction, for a fresh address of Premium audio (the one in
     * the snapshot does not open a private file and an expiring one is never stored) and for the questions a submitted
     * practice run has to still hold.
     */
    public AttemptStructureResult execute(UUID userId, UUID attemptId) {
        Stored stored = transaction.execute(status -> read(userId, attemptId));
        boolean hasAudio = stored.structure().sections().stream().anyMatch(section -> audio(section.snapshot()) != null);
        if (!hasAudio && !stored.submittedPractice()) return stored.structure();
        Optional<ContentPackageProvider.PackageVersion> version = publishedVersion(stored.packageVersionId());
        if (stored.submittedPractice()) version.ifPresent(published -> requireEveryQuestion(published, stored.structure()));
        return version.map(published -> withFreshAudio(published, stored.structure())).orElseGet(stored::structure);
    }

    private Stored read(UUID userId, UUID attemptId) {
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
        return new Stored(attempt.getPackageVersionId(), new AttemptStructureResult(values, java.time.Instant.now()),
                attempt.getAttemptType() == com.ieltspath.assessment.domain.vo.AttemptType.OFFICIAL_PRACTICE
                        && attempt.getStatus() == com.ieltspath.assessment.domain.vo.AttemptStatus.SUBMITTED);
    }

    /** If Content cannot answer, the learner still gets the questions, with the stored address. */
    private Optional<ContentPackageProvider.PackageVersion> publishedVersion(UUID packageVersionId) {
        try {
            return content.findPackageVersion(packageVersionId);
        } catch (ContentUnavailableException unavailable) {
            log.warn("Package version unavailable for an attempt: packageVersion={}", packageVersionId);
            return Optional.empty();
        }
    }

    private void requireEveryQuestion(ContentPackageProvider.PackageVersion version, AttemptStructureResult structure) {
        Map<UUID, Integer> published = new HashMap<>();
        version.sections().forEach(section -> published.put(section.sectionId(), section.items().size()));
        boolean missing = structure.sections().stream().anyMatch(section ->
                section.items().size() < published.getOrDefault(section.contentSectionId(), 0));
        if (missing) throw new AttemptNotRebuildableException();
    }

    private AttemptStructureResult withFreshAudio(ContentPackageProvider.PackageVersion version,
                                                  AttemptStructureResult structure) {
        Map<UUID, String> expiring = new HashMap<>();
        version.sections().stream()
                .filter(section -> section.audio() != null
                        && !section.audio().mediaUrl().equals(section.audio().stableUrl()))
                .forEach(section -> expiring.put(section.sectionId(), section.audio().mediaUrl()));
        if (expiring.isEmpty()) return structure;
        return new AttemptStructureResult(structure.sections().stream()
                .map(section -> expiring.containsKey(section.contentSectionId())
                        ? new AttemptStructureResult.Section(section.id(), section.contentSectionId(),
                        section.sortOrder(), section.partNo(),
                        readdressed(section.snapshot(), expiring.get(section.contentSectionId())), section.items(),
                        section.startedAt(), section.completedAt(), section.deadlineAt())
                        : section)
                .toList(), structure.serverNow());
    }

    /** The audio object of a section snapshot, or null when the section has none. */
    private ObjectNode audio(String snapshot) {
        try {
            return snapshot != null && json.readTree(snapshot) instanceof ObjectNode section
                    && section.get("audio") instanceof ObjectNode audio ? audio : null;
        } catch (JsonProcessingException unreadable) {
            return null;
        }
    }

    private String readdressed(String snapshot, String url) {
        try {
            if (json.readTree(snapshot) instanceof ObjectNode section && section.get("audio") instanceof ObjectNode audio) {
                audio.put("url", url);
                return json.writeValueAsString(section);
            }
            return snapshot;
        } catch (JsonProcessingException unreadable) {
            return snapshot;
        }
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
