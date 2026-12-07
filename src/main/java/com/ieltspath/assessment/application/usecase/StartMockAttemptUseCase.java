package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.exception.PremiumRequiredException;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.LearnerEntitlement;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.PackageNotAttemptableException;
import com.ieltspath.assessment.domain.service.MockExamClock;
import com.ieltspath.assessment.domain.vo.Skill;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Starts a mock exam for a learner, called by Learning after the fee is taken. Deliberately not transactional: Content
 * and Access are read before a database connection is taken, and {@link MockAttemptCreator} writes in its own transaction.
 */
@Service
public class StartMockAttemptUseCase {
    private final ContentPackageProvider content;
    private final LearnerEntitlement entitlement;
    private final MockAttemptCreator creator;

    public StartMockAttemptUseCase(ContentPackageProvider content, LearnerEntitlement entitlement,
                                   MockAttemptCreator creator) {
        this.content = content;
        this.entitlement = entitlement;
        this.creator = creator;
    }

    public MockAttemptCreator.Started execute(UUID userId, UUID requestId, UUID packageVersionId) {
        var offer = validated(packageVersionId);
        return creator.create(userId, requestId, offer.version(), offer.sections(), offer.premium());
    }

    /** Refuses what a start would refuse, without starting: the exam not fit to take, a Premium test, a reached limit. */
    public MockAttemptCreator.Eligibility check(UUID userId, UUID packageVersionId) {
        var offer = validated(packageVersionId);
        return creator.check(userId, offer.premium());
    }

    private record Offer(ContentPackageProvider.PackageVersion version, List<ContentPackageProvider.Section> sections,
                         boolean premium) {}

    private Offer validated(UUID packageVersionId) {
        var version = content.findPackageVersion(packageVersionId)
                .orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy phiên bản đề thi thử."));
        if (!"MOCK_TEST".equals(version.packageType())) {
            throw new PackageNotAttemptableException("Gói này không phải đề thi thử.");
        }
        boolean premium = entitlement.premium();
        if (version.requiredFeatureKey() != null && !premium) throw new PremiumRequiredException();
        List<ContentPackageProvider.Section> sections = version.sections().stream()
                .sorted(Comparator.comparingInt(ContentPackageProvider.Section::sortOrder)).toList();
        requireFullExam(sections);
        return new Offer(version, sections, premium);
    }

    /** The four skills in exam order, each with a clock on its first section; Content checks the same when publishing. */
    static void requireFullExam(List<ContentPackageProvider.Section> sections) {
        int position = -1;
        for (Skill skill : MockExamClock.ORDER) {
            List<ContentPackageProvider.Section> ofSkill = sections.stream()
                    .filter(section -> skill.name().equals(section.skill())).toList();
            if (ofSkill.isEmpty()) throw new PackageNotAttemptableException("Đề thi thử chưa đủ bốn kỹ năng.");
            int first = sections.indexOf(ofSkill.getFirst());
            if (first <= position || sections.indexOf(ofSkill.getLast()) - first != ofSkill.size() - 1) {
                throw new PackageNotAttemptableException("Các phần của đề thi thử chưa theo đúng thứ tự thi.");
            }
            position = first + ofSkill.size() - 1;
            Integer clock = ofSkill.getFirst().timeLimitSeconds();
            if (clock == null || clock <= 0) {
                throw new PackageNotAttemptableException("Mỗi kỹ năng của đề thi thử cần có thời gian làm bài.");
            }
        }
        if (sections.size() != sections.stream().filter(s -> s.skill() != null).count()
                || position != sections.size() - 1) {
            throw new PackageNotAttemptableException("Đề thi thử có phần không thuộc bốn kỹ năng thi.");
        }
    }
}
