package com.ieltspath.assessment.infrastructure.persistence.adapter;
import com.ieltspath.assessment.domain.entity.LearnerSubmission;
import com.ieltspath.assessment.domain.repository.LearnerSubmissionRepository;
import com.ieltspath.assessment.infrastructure.persistence.mapper.AssessmentPersistenceMapper;
import com.ieltspath.assessment.infrastructure.persistence.repository.LearnerSubmissionJpaRepository;
import org.springframework.stereotype.Component;
import java.util.Optional; import java.util.UUID;
@Component public class LearnerSubmissionRepositoryAdapter implements LearnerSubmissionRepository {
 private final LearnerSubmissionJpaRepository repository; private final AssessmentPersistenceMapper mapper;
 public LearnerSubmissionRepositoryAdapter(LearnerSubmissionJpaRepository repository, AssessmentPersistenceMapper mapper){this.repository=repository;this.mapper=mapper;}
 // Flushed at once: grading jobs are inserted by plain SQL that selects from this row in the same transaction.
 public LearnerSubmission save(LearnerSubmission value){return mapper.toDomain(repository.saveAndFlush(mapper.toEntity(value)));}
 public Optional<LearnerSubmission> findById(UUID id){return repository.findById(id).map(mapper::toDomain);}
 public Optional<LearnerSubmission> findByUserIdAndSubmissionKey(UUID userId,String key){return repository.findByUserIdAndSubmissionKey(userId,key).map(mapper::toDomain);}
}
