package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.command.StartAssessmentAttemptCommand;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.PlacementAttemptLock;
import com.ieltspath.assessment.application.result.AssessmentAttemptResult;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.entity.AttemptItemKnowledgePoint;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.exception.PackageNotAttemptableException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemKnowledgePointRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.AttemptScope;
import com.ieltspath.assessment.domain.vo.Skill;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Writes an attempt and freezes what its results are interpreted against: section text, the question without its
 * answer, the answer (kept server-side) and Content's knowledge-point mapping. None of it is re-read from Content.
 */
@Service
public class AttemptCreator {
    private final AssessmentAttemptRepository attempts;
    private final AttemptSectionRepository sections;
    private final AttemptItemRepository items;
    private final AttemptItemKnowledgePointRepository knowledgeSnapshot;
    private final ObjectMapper json;
    private final PlacementAttemptLock placementLock;
    private final int placementLimit;
    private final com.ieltspath.assessment.application.port.TestExaminerReviewStore testReviews;

    public AttemptCreator(AssessmentAttemptRepository attempts, AttemptSectionRepository sections,
                          AttemptItemRepository items, AttemptItemKnowledgePointRepository knowledgeSnapshot,
                          ObjectMapper json, PlacementAttemptLock placementLock,
                          @org.springframework.beans.factory.annotation.Value("${assessment.placement.limit-per-24h:3}") int placementLimit,
                          com.ieltspath.assessment.application.port.TestExaminerReviewStore testReviews) {
        this.attempts = attempts;
        this.sections = sections;
        this.items = items;
        this.knowledgeSnapshot = knowledgeSnapshot;
        this.json = json;
        this.placementLock = placementLock;
        this.placementLimit = placementLimit;
        this.testReviews = testReviews;
    }

    /** MVP packages define no time limit, so {@code expiresAt} is always null; the client never sets it. */
    @Transactional
    public AssessmentAttemptResult create(StartAssessmentAttemptCommand command, AttemptType type,
                                          ContentPackageProvider.PackageVersion packageVersion) {
        return create(command, type, packageVersion, packageVersion.sections(), AttemptScope.FULL, null, null);
    }

    @Transactional
    public AssessmentAttemptResult create(StartAssessmentAttemptCommand command, AttemptType type,
                                          ContentPackageProvider.PackageVersion packageVersion,
                                          List<ContentPackageProvider.Section> selectedSections,
                                          AttemptScope scope, Skill skill, Instant expiresAt) {
        return create(command, type, packageVersion, selectedSections, scope, skill, expiresAt,
                type == AttemptType.PLACEMENT ? packageVersion.placementPool() : null);
    }

    @Transactional
    public AssessmentAttemptResult create(StartAssessmentAttemptCommand command, AttemptType type,
                                          ContentPackageProvider.PackageVersion packageVersion,
                                          List<ContentPackageProvider.Section> selectedSections,
                                          AttemptScope scope, Skill skill, Instant expiresAt,
                                          com.ieltspath.assessment.domain.vo.PlacementPool placementPool) {
        if (selectedSections.isEmpty() || selectedSections.stream().anyMatch(section -> section.items().isEmpty())) {
            throw new PackageNotAttemptableException("Gói đề thi có phần chưa có câu hỏi nào.");
        }
        if (type == AttemptType.OFFICIAL_PRACTICE && packageVersion.packageId() == null) {
            throw new PackageNotAttemptableException("Thiếu thông tin định danh của gói đề thi.");
        }
        if (type == AttemptType.PLACEMENT) {
            placementLock.lockStartsOf(command.userId());
            // Opening the test again (a reload, a second tab, a double click) continues the unfinished attempt instead of
            // taking another of the limited starts.
            var unfinished = attempts.findNewestFirst(command.userId(), command.packageVersionId(), AttemptType.PLACEMENT)
                    .stream().filter(existing -> existing.getStatus() == AttemptStatus.IN_PROGRESS).findFirst();
            if (unfinished.isPresent()) return AssessmentAttemptResult.from(unfinished.get());
            long count = attempts.countPlacementAttemptsSince(command.userId(), Instant.now().minusSeconds(86400));
            if (count >= placementLimit) throw new com.ieltspath.assessment.domain.exception.PlacementLimitReachedException();
        }
        if (type == AttemptType.COURSE_GATE && testReviews.hasPendingCourseTest(command.userId(), command.packageVersionId())) {
            throw new com.ieltspath.assessment.domain.exception.PendingTestGradingException(
                    com.ieltspath.assessment.domain.exception.PendingTestGradingException.Reason.COURSE_TEST_PENDING);
        }
        var attempt = AssessmentAttempt.start(command.userId(), command.packageVersionId(), packageVersion.packageId(),
                type, command.mode(), command.channel(), expiresAt, scope, skill, placementPool, packageVersion.title());
        attempts.save(attempt);

        var sectionEntities = new ArrayList<AttemptSection>();
        var itemEntities = new ArrayList<AttemptItem>();
        var knowledgeEntities = new ArrayList<AttemptItemKnowledgePoint>();
        for (var section : selectedSections) {
            UUID sectionId = UUID.randomUUID();
            sectionEntities.add(new AttemptSection(sectionId, attempt.getId(), section.sectionId(),
                    section.sortOrder(), sectionSnapshot(section), null, null, section.partNo()));
            for (var item : section.items()) {
                UUID itemId = UUID.randomUUID();
                itemEntities.add(new AttemptItem(itemId, sectionId, item.questionVersionId(), item.sortOrder(),
                        questionSnapshot(item), answerSnapshot(item), knowledgeSnapshot(item)));
                for (var mapping : item.knowledgePoints()) {
                    knowledgeEntities.add(new AttemptItemKnowledgePoint(itemId, mapping.knowledgePointId(),
                            mapping.weight()));
                }
            }
        }
        sections.saveAll(sectionEntities);
        items.saveAll(itemEntities);
        if (!knowledgeEntities.isEmpty()) {
            knowledgeSnapshot.saveAll(knowledgeEntities);
        }
        return AssessmentAttemptResult.from(attempt);
    }

    /** Audio transcripts are frozen server-side, separately from the learner's audio metadata. */
    private String sectionSnapshot(ContentPackageProvider.Section section) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("title", section.title());
        snapshot.put("skill", section.skill());
        snapshot.put("instructions", section.instructions());
        snapshot.put("partNo", section.partNo());
        snapshot.put("timeLimitSeconds", section.timeLimitSeconds());
        snapshot.put("groups", section.groups().stream().map(this::groupSnapshot).toList());
        if (section.audio() != null) {
            Map<String, Object> audio = new LinkedHashMap<>();
            audio.put("url", section.audio().stableUrl());
            audio.put("durationSeconds", section.audio().durationSeconds());
            snapshot.put("audio", audio);
            Map<String, Object> solution = new LinkedHashMap<>();
            solution.put("transcript", section.audio().transcript());
            snapshot.put("solution", solution);
        } else if (section.passage() != null) {
            snapshot.put("passage", section.passage());
        }
        return write(snapshot);
    }

    private Map<String, Object> groupSnapshot(ContentPackageProvider.QuestionGroup group) {
        if (group.groupId() == null || group.formatCode() == null) {
            throw new PackageNotAttemptableException("Mỗi nhóm câu hỏi phải có mã định danh và mã định dạng.");
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("groupId", group.groupId());
        snapshot.put("sortOrder", group.sortOrder());
        snapshot.put("formatCode", group.formatCode());
        snapshot.put("instructions", group.instructions() == null ? "" : group.instructions());
        return snapshot;
    }

    /** What the learner sees: stem and options (null for a fill question), never the answer. */
    private String questionSnapshot(ContentPackageProvider.Item item) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("stem", item.stem());
        snapshot.put("options", item.options());
        snapshot.put("groupId", item.groupId());
        if (!item.images().isEmpty()) snapshot.put("images", item.images());
        return write(snapshot);
    }

    /** Server-side only; read by the auto-grader and by learner solutions once the result allows them. */
    private String answerSnapshot(ContentPackageProvider.Item item) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("answerSpec", item.answerSpec());
        snapshot.put("explanation", item.explanation());
        snapshot.put("maxScore", item.maxScore());
        return write(snapshot);
    }

    private String knowledgeSnapshot(ContentPackageProvider.Item item) {
        List<Map<String, Object>> snapshot = item.knowledgePoints().stream()
                .map(mapping -> {
                    Map<String, Object> value = new LinkedHashMap<>();
                    value.put("knowledgePointId", mapping.knowledgePointId());
                    value.put("weight", mapping.weight());
                    return value;
                })
                .toList();
        return write(snapshot);
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Attempt snapshot could not be serialized", exception);
        }
    }
}
