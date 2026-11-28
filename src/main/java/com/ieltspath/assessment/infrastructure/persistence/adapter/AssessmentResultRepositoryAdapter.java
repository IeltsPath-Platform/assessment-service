package com.ieltspath.assessment.infrastructure.persistence.adapter;
import com.ieltspath.assessment.domain.entity.AssessmentResult;
import com.ieltspath.assessment.domain.repository.AssessmentResultRepository;
import com.ieltspath.assessment.infrastructure.persistence.mapper.AssessmentPersistenceMapper;
import com.ieltspath.assessment.infrastructure.persistence.repository.AssessmentResultJpaRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.Optional; import java.util.UUID;
@Component public class AssessmentResultRepositoryAdapter implements AssessmentResultRepository {
 private final AssessmentResultJpaRepository repository; private final AssessmentPersistenceMapper mapper;
 private final JdbcTemplate jdbc;
 public AssessmentResultRepositoryAdapter(AssessmentResultJpaRepository repository, AssessmentPersistenceMapper mapper,
                                          JdbcTemplate jdbc){this.repository=repository;this.mapper=mapper;this.jdbc=jdbc;}
 public AssessmentResult save(AssessmentResult value){return mapper.toDomain(repository.save(mapper.toEntity(value)));}
 public Optional<AssessmentResult> findLatestByAttemptId(UUID id){return repository.findTopByAttemptIdOrderByResultVersionDesc(id).map(mapper::toDomain);}
 public Optional<AssessmentResult> findLatestCompletedByAttemptId(UUID id){return repository.findTopByAttemptIdAndStatusOrderByResultVersionDesc(id,AssessmentResult.COMPLETED).map(mapper::toDomain);}

    public Optional<AssessmentResult> findLatestForUpdateByAttemptId(UUID id) {
        return repository.findForUpdateByAttemptId(id, PageRequest.of(0, 1)).stream().findFirst().map(mapper::toDomain);
    }

    public Optional<AssessmentResult> findForUpdateById(UUID id) {
        return repository.findForUpdateById(id).map(mapper::toDomain);
    }

    public void lockForAttempt(UUID attemptId) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, "assessment-result:" + attemptId);
    }
}
