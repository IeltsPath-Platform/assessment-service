package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.command.StartAssessmentAttemptCommand;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.MockAttemptStarts;
import com.ieltspath.assessment.application.port.PlacementAttemptLock;
import com.ieltspath.assessment.application.result.AssessmentAttemptResult;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.MockLimitReachedException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.domain.vo.AttemptScope;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Writes a mock attempt in one transaction: the learner's start lock, the replay of a request already seen, the limit of
 * the last 24 hours, the snapshot and the opening of the first skill. Free and Premium learners have separate limits.
 * A learner has one mock exam open at a time: asking again while one runs returns it and opens nothing.
 */
@Service
public class MockAttemptCreator {
    /** How a start ended: a new exam, the exam this same request opened before, or the exam the learner already had open. */
    public enum Outcome { CREATED, REPLAYED, ALREADY_OPEN }

    public record Started(AssessmentAttemptResult attempt, Outcome outcome) {}

    /** What a learner may do now: the exam already open, if any. A reached limit is thrown instead. */
    public record Eligibility(UUID openAttemptId) {}

    private final AssessmentAttemptRepository attempts;
    private final MockAttemptStarts starts;
    private final PlacementAttemptLock lock;
    private final AttemptCreator creator;
    private final MockExamProgress progress;
    private final int freeLimit;
    private final int premiumLimit;

    public MockAttemptCreator(AssessmentAttemptRepository attempts, MockAttemptStarts starts, PlacementAttemptLock lock,
                              AttemptCreator creator, MockExamProgress progress,
                              @Value("${assessment.mock.limit-per-24h.free:1}") int freeLimit,
                              @Value("${assessment.mock.limit-per-24h.premium:3}") int premiumLimit) {
        this.attempts = attempts;
        this.starts = starts;
        this.lock = lock;
        this.creator = creator;
        this.progress = progress;
        this.freeLimit = freeLimit;
        this.premiumLimit = premiumLimit;
    }

    public int limitFor(boolean premium) {
        return premium ? premiumLimit : freeLimit;
    }

    @Transactional
    public Started create(UUID userId, UUID requestId, ContentPackageProvider.PackageVersion version,
                          List<ContentPackageProvider.Section> sections, boolean premium) {
        lock.lockMockStartsOf(userId);
        if (starts.usedByAnotherLearner(requestId, userId)) {
            throw new AssessmentNotFoundException("Không tìm thấy yêu cầu bắt đầu thi thử.");
        }
        var replayed = starts.findAttemptId(requestId, userId).flatMap(attempts::findById);
        if (replayed.isPresent()) return new Started(AssessmentAttemptResult.from(replayed.get()), Outcome.REPLAYED);

        var open = openExam(userId);
        if (open.isPresent()) return new Started(AssessmentAttemptResult.from(open.get()), Outcome.ALREADY_OPEN);

        int limit = limitFor(premium);
        if (attempts.countMockAttemptsSince(userId, Instant.now().minusSeconds(86_400)) >= limit) {
            throw new MockLimitReachedException(limit);
        }
        var command = new StartAssessmentAttemptCommand(userId, version.packageVersionId(), AttemptMode.TIMED,
                AttemptChannel.WEB);
        var created = creator.create(command, AttemptType.MOCK, version, sections, AttemptScope.FULL, null, null, null);
        var attempt = attempts.findById(created.id()).orElseThrow();
        progress.begin(attempt);
        starts.record(requestId, userId, created.id());
        return new Started(AssessmentAttemptResult.from(attempts.findById(created.id()).orElseThrow()), Outcome.CREATED);
    }

    /** Whether a start would be accepted right now, without starting anything; used before the learner pays. */
    @Transactional
    public Eligibility check(UUID userId, boolean premium) {
        lock.lockMockStartsOf(userId);
        var open = openExam(userId);
        if (open.isPresent()) return new Eligibility(open.get().getId());
        int limit = limitFor(premium);
        if (attempts.countMockAttemptsSince(userId, Instant.now().minusSeconds(86_400)) >= limit) {
            throw new MockLimitReachedException(limit);
        }
        return new Eligibility(null);
    }

    /** What the learner has used of the 24-hour limit; {@code nextAt} is when a slot comes back, null while one is free. */
    public record Allowance(int limit, int used, Instant nextAt) {
        public int left() { return Math.max(0, limit - used); }
    }

    public Allowance allowance(UUID userId, boolean premium) {
        Instant since = Instant.now().minusSeconds(86_400);
        int limit = limitFor(premium);
        int used = (int) attempts.countMockAttemptsSince(userId, since);
        Instant nextAt = used >= limit ? attempts.earliestMockAttemptSince(userId, since)
                .map(first -> first.plusSeconds(86_400)).orElse(null) : null;
        return new Allowance(limit, used, nextAt);
    }

    /** The learner's running exam. One nobody finished is closed first, so it does not block the next one. */
    private java.util.Optional<com.ieltspath.assessment.domain.aggregate.AssessmentAttempt> openExam(UUID userId) {
        var running = attempts.findRunningMockAttempt(userId);
        if (running.isEmpty()) return running;
        progress.advance(running.get(), Instant.now());
        return running.filter(attempt -> attempt.getStatus() == AttemptStatus.IN_PROGRESS);
    }
}