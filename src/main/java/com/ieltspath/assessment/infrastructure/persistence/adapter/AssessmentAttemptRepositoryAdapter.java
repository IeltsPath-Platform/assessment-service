package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.infrastructure.persistence.mapper.AssessmentPersistenceMapper;
import com.ieltspath.assessment.infrastructure.persistence.repository.AssessmentAttemptJpaRepository;
import org.springframework.stereotype.Component;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class AssessmentAttemptRepositoryAdapter implements AssessmentAttemptRepository {
    private final AssessmentAttemptJpaRepository repository; private final AssessmentPersistenceMapper mapper;
    public AssessmentAttemptRepositoryAdapter(AssessmentAttemptJpaRepository repository, AssessmentPersistenceMapper mapper) { this.repository = repository; this.mapper = mapper; }
    public AssessmentAttempt save(AssessmentAttempt value) { return mapper.toDomain(repository.save(mapper.toEntity(value))); }
    public void lockForChange(UUID id) { repository.lockForChange(id); }
    public Optional<AssessmentAttempt> findById(UUID id) { return repository.findById(id).map(mapper::toDomain); }
    public Optional<AssessmentAttempt> findByIdAndUserId(UUID id, UUID userId) { return repository.findByIdAndUserId(id, userId).map(mapper::toDomain); }
    public List<AssessmentAttempt> findByUserId(UUID userId) { return repository.findByUserIdOrderByCreatedAtDesc(userId).stream().map(mapper::toDomain).toList(); }
    public List<AssessmentAttempt> findNewestFirst(UUID userId, UUID packageVersionId,
                                                   com.ieltspath.assessment.domain.vo.AttemptType type) {
        return repository.findByUserIdAndPackageVersionIdAndAttemptTypeOrderByCreatedAtDesc(userId, packageVersionId, type)
                .stream().map(mapper::toDomain).toList();
    }
    public long countPlacementAttemptsSince(UUID userId, java.time.Instant since) {
        // A cancelled attempt is not counted: Learning gives its slot back when the assignment is released.
        return repository.countByUserIdAndAttemptTypeAndCreatedAtGreaterThanEqualAndStatusNot(userId,
                com.ieltspath.assessment.domain.vo.AttemptType.PLACEMENT, since,
                com.ieltspath.assessment.domain.vo.AttemptStatus.CANCELLED);
    }

    public long countMockAttemptsSince(UUID userId, java.time.Instant since) {
        return repository.countMockAttemptsStartedSince(userId, since);
    }
    public Optional<java.time.Instant> earliestMockAttemptSince(UUID userId, java.time.Instant since) {
        return Optional.ofNullable(repository.earliestMockAttemptStartedSince(userId, since));
    }
    public Optional<AssessmentAttempt> findRunningMockAttempt(UUID userId) {
        return repository.findFirstByUserIdAndAttemptTypeAndStatusOrderByCreatedAtDesc(userId,
                com.ieltspath.assessment.domain.vo.AttemptType.MOCK,
                com.ieltspath.assessment.domain.vo.AttemptStatus.IN_PROGRESS).map(mapper::toDomain);
    }
    public List<UUID> findRunningMockAttemptIds(int limit) {
        return repository.findRunningMockAttemptIds(org.springframework.data.domain.PageRequest.of(0, limit));
    }
    public Optional<AssessmentAttempt> lockRunningById(UUID id) {
        return repository.lockRunningById(id).map(mapper::toDomain);
    }
}