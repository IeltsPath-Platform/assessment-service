package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.command.CreateGradingJobCommand;
import com.ieltspath.assessment.application.result.GradingJobResult;
import com.ieltspath.assessment.domain.entity.GradingJob;
import com.ieltspath.assessment.domain.exception.*;
import com.ieltspath.assessment.domain.repository.*;
import com.ieltspath.assessment.domain.vo.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant; import java.util.UUID;

@Service public class CreateGradingJobUseCase {
    private final GradingJobRepository jobs; private final LearnerSubmissionRepository submissions;
    public CreateGradingJobUseCase(GradingJobRepository jobs,LearnerSubmissionRepository submissions){this.jobs=jobs;this.submissions=submissions;}
    @Transactional public GradingJobResult execute(CreateGradingJobCommand c){
        var submission=submissions.findById(c.submissionId()).orElseThrow(()->new AssessmentNotFoundException("Không tìm thấy bài nộp của học viên."));
        if(!submission.userId().equals(c.userId())) throw new AssessmentAccessDeniedException("Bài nộp này không thuộc về tài khoản hiện tại.");
        if(c.skill()!=Skill.WRITING&&c.skill()!=Skill.SPEAKING) throw new InvalidAssessmentStateException("Chỉ hỗ trợ chấm bài kỹ năng Writing hoặc Speaking.");
        if(c.gradingMode()==GradingMode.AI&&c.pointCostSnapshot()==null) throw new InvalidAssessmentStateException("Chấm bằng AI yêu cầu thông tin mức điểm quy đổi.");
        // An examiner job made here would spend no credit and has no review to grade, so it would stay open for ever and
        // count against the examiner. A learner sends work to an examiner through Learning.
        if(c.gradingMode()==GradingMode.HUMAN) throw new InvalidAssessmentStateException("Vui lòng gửi bài cho giáo viên từ màn làm bài.");
        if(c.examinerId()!=null) throw new InvalidAssessmentStateException("Chế độ chấm AI không hỗ trợ chọn giáo viên.");
        var now=Instant.now();
        var saved=jobs.save(new GradingJob(UUID.randomUUID(),c.submissionId(),c.userId(),c.skill(),c.gradingMode(),GradingJobStatus.QUEUED,c.pointCostSnapshot(),c.idempotencyKey(),now,null,null,null));
        return new GradingJobResult(saved.id(),saved.submissionId(),saved.userId(),saved.skill(),saved.gradingMode(),saved.status(),saved.pointCostSnapshot(),saved.idempotencyKey(),saved.createdAt(),saved.completedAt());
    }
}
