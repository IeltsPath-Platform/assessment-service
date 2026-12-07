package com.ieltspath.assessment.application.usecase;
import com.ieltspath.assessment.application.result.AssessmentAttemptResult;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import org.springframework.stereotype.Service; import org.springframework.transaction.annotation.Transactional; import java.util.UUID;
@Service public class GetAssessmentAttemptUseCase {
 private final AssessmentAttemptRepository repository; private final MockExamProgress mockProgress; public GetAssessmentAttemptUseCase(AssessmentAttemptRepository repository, MockExamProgress mockProgress){this.repository=repository; this.mockProgress=mockProgress;}
 @Transactional public AssessmentAttemptResult execute(UUID userId,UUID id){var a=repository.findByIdAndUserId(id,userId).orElseThrow(()->new AssessmentNotFoundException("Không tìm thấy lượt làm bài thi. Vui lòng kiểm tra lại.")); mockProgress.advance(a, java.time.Instant.now()); return AssessmentAttemptResult.from(repository.findById(id).orElse(a));}
}
