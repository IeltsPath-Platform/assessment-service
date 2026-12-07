package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.command.StartAssessmentAttemptCommand;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.PlacementAttemptLock;
import com.ieltspath.assessment.application.result.AssessmentAttemptResult;
import com.ieltspath.assessment.domain.exception.MockLimitReachedException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.domain.vo.AttemptScope;
import com.ieltspath.assessment.domain.vo.AttemptType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Writes a mock attempt in one transaction: the learner's start lock, the limit of the last 24 hours, the snapshot and
 * the opening of the first skill. Free and Premium learners have separate limits.
 */
@Service
public class MockAttemptCreator {
    private final AssessmentAttemptRepository attempts;
    private final PlacementAttemptLock lock;
    private final AttemptCreator creator;
    private final MockExamProgress progress;
    private final int freeLimit;
    private final int premiumLimit;

    public MockAttemptCreator(AssessmentAttemptRepository attempts, PlacementAttemptLock lock, AttemptCreator creator,
                              MockExamProgress progress,
                              @Value("${assessment.mock.limit-per-24h.free:1}") int freeLimit,
                              @Value("${assessment.mock.limit-per-24h.premium:3}") int premiumLimit) {
        this.attempts = attempts;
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
    public AssessmentAttemptResult create(UUID userId, ContentPackageProvider.PackageVersion version,
                                          List<ContentPackageProvider.Section> sections, boolean premium) {
        lock.lockMockStartsOf(userId);
        int limit = limitFor(premium);
        if (attempts.countMockAttemptsSince(userId, Instant.now().minusSeconds(86_400)) >= limit) {
            throw new MockLimitReachedException(limit);
        }
        var command = new StartAssessmentAttemptCommand(userId, version.packageVersionId(), AttemptMode.TIMED,
                AttemptChannel.WEB);
        var created = creator.create(command, AttemptType.MOCK, version, sections, AttemptScope.FULL, null, null, null);
        var attempt = attempts.findById(created.id()).orElseThrow();
        progress.begin(attempt);
        return AssessmentAttemptResult.from(attempts.findById(created.id()).orElseThrow());
    }
}
