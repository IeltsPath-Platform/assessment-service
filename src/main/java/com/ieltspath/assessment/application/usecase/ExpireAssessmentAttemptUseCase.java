package com.ieltspath.assessment.application.usecase;
import com.ieltspath.assessment.application.result.AssessmentAttemptResult;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException; import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import org.springframework.stereotype.Service; import org.springframework.transaction.annotation.Transactional; import java.time.Instant; import java.util.UUID;
@Service public class ExpireAssessmentAttemptUseCase {
 private final AssessmentAttemptRepository repository; private final MockExamProgress mockProgress; public ExpireAssessmentAttemptUseCase(AssessmentAttemptRepository repository, MockExamProgress mockProgress){this.repository=repository; this.mockProgress=mockProgress;}
 @Transactional public AssessmentAttemptResult execute(UUID userId,UUID id){var a=repository.findByIdAndUserId(id,userId).orElseThrow(()->new AssessmentNotFoundException("Không tìm thấy lượt làm bài thi. Vui lòng kiểm tra lại.")); if (a.getAttemptType()==com.ieltspath.assessment.domain.vo.AttemptType.MOCK) { mockProgress.advance(a, Instant.now()); return AssessmentAttemptResult.from(repository.findById(id).orElse(a)); } a.expire(Instant.now()); var saved=repository.save(a); return AssessmentAttemptResult.from(saved);}
}
