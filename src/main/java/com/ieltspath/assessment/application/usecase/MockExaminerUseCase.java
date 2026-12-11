package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ieltspath.assessment.application.port.MockExaminerCreditIntents;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.application.port.LearnerEntitlement;
import com.ieltspath.assessment.application.port.MockExaminerStore;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.service.ExaminerAssignmentPolicy;
import com.ieltspath.assessment.application.service.ExaminerAssignmentService;
import com.ieltspath.assessment.application.service.MockExaminerCreditRecovery;
import com.ieltspath.assessment.application.service.MockExaminerResultService;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.SkillScore;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.assessment.domain.exception.PendingMockExaminerException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AssessmentResultRepository;
import com.ieltspath.assessment.domain.repository.SkillScoreRepository;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.GradingSource;
import com.ieltspath.assessment.domain.vo.Skill;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Asking an examiner to grade a mock exam's Writing or Speaking again, at the price of any other examiner review: one
 * human-grading credit per essay, one for the Speaking. Each skill can be asked for once, within the window after the exam,
 * and only where the AI graded what the learner did.
 *
 * <p>The request and its immutable work are persisted before spending credits. Recovery opens the reviews or permanently
 * closes their credit keys; a concurrent retry cannot refund a successful request or revive an aborted generation.
 */
@Service
public class MockExaminerUseCase {
    private static final List<Skill> SKILLS = List.of(Skill.WRITING, Skill.SPEAKING);

    private final AssessmentAttemptRepository attempts;
    private final AssessmentResultRepository results;
    private final SkillScoreRepository skillScores;
    private final MockExaminerStore store;
    private final PlacementSpeakingGradeStore speakingGrades;
    private final MockExaminerCreditIntents intents;
    private final MockExaminerCreditRecovery recovery;
    private final ExaminerAssignmentService assignments;
    private final MockExaminerResultService resultService;
    private final LearnerEntitlement entitlement;
    private final TransactionOperations transaction;
    private final ObjectMapper json;
    private final Duration window;
    private final int minWords;

    public MockExaminerUseCase(AssessmentAttemptRepository attempts, AssessmentResultRepository results,
                               SkillScoreRepository skillScores, MockExaminerStore store,
                               PlacementSpeakingGradeStore speakingGrades, MockExaminerCreditIntents intents,
                               MockExaminerCreditRecovery recovery, ExaminerAssignmentService assignments,
                               MockExaminerResultService resultService, LearnerEntitlement entitlement,
                               TransactionOperations transaction, ObjectMapper json,
                               @Value("${assessment.mock.examiner-window-days:7}") int windowDays,
                               @Value("${assessment.mock.examiner-min-words:50}") int minWords) {
        this.attempts = attempts;
        this.results = results;
        this.skillScores = skillScores;
        this.store = store;
        this.speakingGrades = speakingGrades;
        this.intents = intents;
        this.recovery = recovery;
        this.assignments = assignments;
        this.resultService = resultService;
        this.entitlement = entitlement;
        this.transaction = transaction;
        this.json = json;
        this.window = Duration.ofDays(windowDays);
        this.minWords = minWords;
    }

    public enum Blocked { NOT_GRADED, EXPIRED, TOO_SHORT }

    public enum Status { NONE, PENDING, DONE, CANCELLED }

    /** {@code requestableUntil} is when the window closes; null while the exam is not submitted. */
    public record Overview(boolean premium, Instant requestableUntil, List<SkillOption> skills) {}

    /** {@code blocked} says why the skill cannot be asked for; it is null when it can, or when it already was. */
    public record SkillOption(Skill skill, Status status, int credits, Blocked blocked, boolean cancellable,
                              List<ReviewView> reviews, boolean refundPending, boolean systemSent) {}

    public record ReviewView(UUID jobId, String task, String status, BigDecimal band, String feedback, UUID examinerId,
                             boolean overdue) {}

    /** One review to open: what pays for it, which learner work it is about, and what the examiner is shown. */
    private record Work(UUID sourceId, UUID attemptItemId, String task, String prompt, String essay,
                        ArrayNode recordings, String imagesJson) {}

    public Overview overview(UUID userId, UUID attemptId) {
        AssessmentAttempt attempt = require(userId, attemptId);
        return overview(attempt, entitlement.premium());
    }

    public Overview request(UUID userId, UUID attemptId, Skill skill, UUID examinerId) {
        AssessmentAttempt attempt = require(userId, attemptId);
        requireReviewable(skill);
        List<MockExaminerStore.Review> asked = existing(attemptId, skill);
        if (asked.stream().anyMatch(review -> review.open() && review.creditKey() == null)) {
            throw new PendingMockExaminerException();
        }
        if (!asked.isEmpty()) return overview(attempt, entitlement.premium());
        var intent = intents.current(attemptId, skill.name()).orElse(null);
        if (intent == null) {
            Blocked blocked = blocked(attempt, skill);
            if (blocked != null) throw new InvalidAssessmentStateException(message(blocked));
            UUID generation = UUID.randomUUID();
            var proposed = new MockExaminerCreditIntents.Intent(generation, userId, attemptId, skill.name(), examinerId, "PENDING");
            intent = intents.prepare(proposed, work(attempt, skill).stream()
                    .map(one -> prepare(attempt, skill, generation, one, examinerId)).toList());
        }
        recovery.reconcile(intent.id());
        return overview(attempt, entitlement.premium());
    }

    /** Gives up reviews that are late and can no longer move to another examiner; their credits come back. */
    public Overview cancel(UUID userId, UUID attemptId, Skill skill) {
        AssessmentAttempt attempt = require(userId, attemptId);
        requireReviewable(skill);
        List<MockExaminerStore.Review> asked = existing(attemptId, skill);
        if (asked.isEmpty()) throw new AssessmentNotFoundException("Không tìm thấy yêu cầu chấm bài.");
        if (asked.stream().anyMatch(review -> review.open() && review.creditKey() == null)) {
            throw new PendingMockExaminerException();
        }
        List<MockExaminerStore.Review> open = asked.stream().filter(MockExaminerStore.Review::open).toList();
        List<MockExaminerStore.Review> givenUp = open.stream().filter(review -> mayCancel(review, Instant.now())).toList();
        transaction.executeWithoutResult(status -> {
            // With nothing that may be cancelled, asking about the open ones answers why not.
            (givenUp.isEmpty() ? open : givenUp).forEach(review -> assignments.cancel(userId, review.jobId()));
            existing(attemptId, skill).stream().filter(review -> "CANCELLED".equals(review.jobStatus()))
                    .filter(review -> review.creditKey() != null)
                    .forEach(review -> intents.refundPending(review.creditKey()));
            resultService.apply(attemptId, skill);
        });
        intents.current(attemptId, skill.name()).ifPresent(intent -> recovery.refund(intent.id()));
        return overview(attempt, entitlement.premium());
    }

    private MockExaminerCreditIntents.Work prepare(AssessmentAttempt attempt, Skill skill, UUID generation,
                                                  Work work, UUID examinerId) {
        ObjectNode prompt = json.createObjectNode().put("stem", work.prompt());
        // The chart the learner saw goes with a Task 1 essay.
        if (work.imagesJson() != null) prompt.set("images", images(work.imagesJson()));
        ObjectNode rubric = json.createObjectNode().put("code", "IELTS_" + skill.name()).put("version", 1);
        rubric.putArray("criteria");
        UUID creditKey = UUID.nameUUIDFromBytes(("mock-examiner-credit:" + generation + ":" + work.sourceId())
                .getBytes(StandardCharsets.UTF_8));
        var review = new HumanReviewStore.CreateReview(creditKey, attempt.getUserId(), creditKey,
                "MOCK", skill.name(), work.task(), prompt, work.essay(), rubric, work.recordings(), examinerId);
        return new MockExaminerCreditIntents.Work(creditKey, work.attemptItemId(), review, "PENDING");
    }

    private com.fasterxml.jackson.databind.JsonNode images(String stored) {
        try {
            return json.readTree(stored);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException("A stored mock exam snapshot is not valid JSON", exception);
        }
    }

    private List<Work> work(AssessmentAttempt attempt, Skill skill) {
        if (skill == Skill.WRITING) {
            return longEnough(attempt).stream().map(essay -> new Work(essay.submissionId(),
                    essay.attemptItemId(), essay.task(), essay.prompt(), essay.text(), null, essay.imagesJson())).toList();
        }
        ArrayNode recordings = json.createArrayNode();
        speakingGrades.recordings(attempt.getId(), attempt.getUserId()).forEach(item -> recordings.addObject()
                .put("partNo", item.partNo()).put("questionNo", item.questionNo()).put("question", item.question())
                .put("objectKey", item.objectKey()).put("durationMs", 0));
        UUID key = UUID.nameUUIDFromBytes(("mock-speaking:" + attempt.getId()).getBytes(StandardCharsets.UTF_8));
        return List.of(new Work(key, null, null, "Thi thử IELTS Speaking", null, recordings, null));
    }

    private Overview overview(AssessmentAttempt attempt, boolean premium) {
        List<SkillOption> options = SKILLS.stream().map(skill -> option(attempt, skill)).toList();
        Instant until = attempt.getSubmittedAt() == null ? null : attempt.getSubmittedAt().plus(window);
        return new Overview(premium, until, options);
    }

    private SkillOption option(AssessmentAttempt attempt, Skill skill) {
        List<MockExaminerStore.Review> asked = existing(attempt.getId(), skill);
        Instant now = Instant.now();
        if (asked.isEmpty()) {
            var intent = intents.current(attempt.getId(), skill.name()).orElse(null);
            if (intent != null && !"OPENED".equals(intent.status())) {
                boolean refunding = "REFUND_PENDING".equals(intent.status());
                return new SkillOption(skill, refunding ? Status.CANCELLED : Status.PENDING,
                        intents.work(intent.id()).size(), null, false, List.of(), refunding, false);
            }
            Blocked blocked = blocked(attempt, skill);
            int cost = skill == Skill.SPEAKING ? 1 : longEnough(attempt).size();
            return new SkillOption(skill, Status.NONE, cost, blocked, false, List.of(), false, false);
        }
        Status status = asked.stream().anyMatch(MockExaminerStore.Review::open) ? Status.PENDING
                : asked.stream().anyMatch(review -> review.band() != null) ? Status.DONE : Status.CANCELLED;
        boolean cancellable = asked.stream().anyMatch(review -> review.open() && mayCancel(review, now));
        List<ReviewView> views = asked.stream().map(review -> new ReviewView(review.jobId(), review.task(),
                review.jobStatus(), review.band(), review.feedback(), review.examinerId(),
                review.open() && ExaminerAssignmentPolicy.isOverdue(review.requestedAt(), now))).toList();
        boolean systemSent = asked.stream().anyMatch(review -> review.creditKey() == null);
        return new SkillOption(skill, status, systemSent ? 0 : asked.size(), null, !systemSent && cancellable, views,
                !systemSent && intents.refundPendingFor(attempt.getId(), skill.name()), systemSent);
    }

    /** A late review whose examiner can no longer be changed, the same rule as for any other examiner review. */
    private static boolean mayCancel(MockExaminerStore.Review review, Instant now) {
        return review.creditKey() != null && ExaminerAssignmentPolicy.isOverdue(review.requestedAt(), now)
                && review.examinerChanges() >= ExaminerAssignmentPolicy.MAX_CHANGES;
    }

    private Blocked blocked(AssessmentAttempt attempt, Skill skill) {
        var result = results.findLatestCompletedByAttemptId(attempt.getId()).orElse(null);
        boolean aiGraded = result != null && skillScores.findByResultId(result.id()).stream()
                .anyMatch((SkillScore score) -> score.skill() == skill && score.gradingSource() == GradingSource.AI);
        if (!aiGraded || attempt.getSubmittedAt() == null) return Blocked.NOT_GRADED;
        if (attempt.getSubmittedAt().plus(window).isBefore(Instant.now())) return Blocked.EXPIRED;
        if (skill == Skill.WRITING && longEnough(attempt).isEmpty()) return Blocked.TOO_SHORT;
        if (skill == Skill.SPEAKING && speakingGrades.recordings(attempt.getId(), attempt.getUserId()).isEmpty()) {
            return Blocked.NOT_GRADED;
        }
        return null;
    }

    private List<MockExaminerStore.Essay> longEnough(AssessmentAttempt attempt) {
        return store.gradedEssays(attempt.getId(), attempt.getUserId()).stream()
                .filter(essay -> essay.text().trim().split("\\s+").length >= minWords).toList();
    }

    private List<MockExaminerStore.Review> existing(UUID attemptId, Skill skill) {
        return store.reviews(attemptId).stream().filter(review -> skill.name().equals(review.skill())).toList();
    }

    private AssessmentAttempt require(UUID userId, UUID attemptId) {
        return attempts.findByIdAndUserId(attemptId, userId)
                .filter(attempt -> attempt.getAttemptType() == AttemptType.MOCK)
                .orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy lượt thi thử."));
    }

    private static void requireReviewable(Skill skill) {
        if (!SKILLS.contains(skill)) {
            throw new InvalidAssessmentStateException("Chỉ có thể nhờ giáo viên chấm Writing hoặc Speaking.");
        }
    }

    private static String message(Blocked blocked) {
        return switch (blocked) {
            case NOT_GRADED -> "Chỉ nhờ giáo viên được khi phần này đã có bài làm và đã được chấm tự động.";
            case EXPIRED -> "Đã hết thời hạn nhờ giáo viên chấm cho lượt thi này.";
            case TOO_SHORT -> "Bài viết quá ngắn để nhờ giáo viên chấm.";
        };
    }

}
