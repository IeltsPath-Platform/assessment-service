package com.ieltspath.assessment.infrastructure.persistence.repository;

import com.ieltspath.assessment.infrastructure.persistence.entity.AssessmentAttemptJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;

@Repository
public interface AssessmentAttemptJpaRepository extends JpaRepository<AssessmentAttemptJpaEntity, UUID> {
    Optional<AssessmentAttemptJpaEntity> findByIdAndUserId(UUID id, UUID userId);

    @org.springframework.data.jpa.repository.Query(value = "select id from assessment_attempts where id = :id for update",
            nativeQuery = true)
    Optional<UUID> lockForChange(@org.springframework.data.repository.query.Param("id") UUID id);
    List<AssessmentAttemptJpaEntity> findByUserIdOrderByCreatedAtDesc(UUID userId);
    List<AssessmentAttemptJpaEntity> findByUserIdAndPackageVersionIdAndAttemptTypeOrderByCreatedAtDesc(
            UUID userId, UUID packageVersionId, com.ieltspath.assessment.domain.vo.AttemptType attemptType);
    long countByUserIdAndAttemptTypeAndCreatedAtGreaterThanEqualAndStatusNot(UUID userId,
            com.ieltspath.assessment.domain.vo.AttemptType attemptType, Instant since,
            com.ieltspath.assessment.domain.vo.AttemptStatus status);

    /** Mock attempts started since then. A cancelled or refundable attempt gave its slot back. */
    @org.springframework.data.jpa.repository.Query("select count(a) from AssessmentAttemptJpaEntity a "
            + "where a.userId = :userId and a.attemptType = com.ieltspath.assessment.domain.vo.AttemptType.MOCK "
            + "and a.createdAt >= :since and a.status <> com.ieltspath.assessment.domain.vo.AttemptStatus.CANCELLED "
            + "and not exists (select 1 from AssessmentResultJpaEntity r where r.attemptId = a.id and r.refundable = true)")
    long countMockAttemptsStartedSince(@org.springframework.data.repository.query.Param("userId") UUID userId,
                                       @org.springframework.data.repository.query.Param("since") Instant since);

    /** When the oldest counted mock attempt since then started: its slot is the first to come back. */
    @org.springframework.data.jpa.repository.Query("select min(a.createdAt) from AssessmentAttemptJpaEntity a "
            + "where a.userId = :userId and a.attemptType = com.ieltspath.assessment.domain.vo.AttemptType.MOCK "
            + "and a.createdAt >= :since and a.status <> com.ieltspath.assessment.domain.vo.AttemptStatus.CANCELLED "
            + "and not exists (select 1 from AssessmentResultJpaEntity r where r.attemptId = a.id and r.refundable = true)")
    Instant earliestMockAttemptStartedSince(@org.springframework.data.repository.query.Param("userId") UUID userId,
                                            @org.springframework.data.repository.query.Param("since") Instant since);

    @org.springframework.data.jpa.repository.Query("select a.id from AssessmentAttemptJpaEntity a where a.attemptType = "
            + "com.ieltspath.assessment.domain.vo.AttemptType.MOCK and a.status = "
            + "com.ieltspath.assessment.domain.vo.AttemptStatus.IN_PROGRESS order by a.createdAt")
    List<UUID> findRunningMockAttemptIds(org.springframework.data.domain.Pageable page);

    Optional<AssessmentAttemptJpaEntity> findFirstByUserIdAndAttemptTypeAndStatusOrderByCreatedAtDesc(UUID userId,
            com.ieltspath.assessment.domain.vo.AttemptType attemptType,
            com.ieltspath.assessment.domain.vo.AttemptStatus status);

    @org.springframework.data.jpa.repository.Query(value = "select * from assessment_attempts where id = :id "
            + "and status = 'IN_PROGRESS' for update skip locked", nativeQuery = true)
    Optional<AssessmentAttemptJpaEntity> lockRunningById(@org.springframework.data.repository.query.Param("id") UUID id);
}
