package com.ieltspath.assessment.domain.exception;

/** A system review already owns the skill, so a paid request would duplicate examiner work. */
public class PendingMockExaminerException extends AssessmentDomainException {
    public PendingMockExaminerException() {
        super("Phần này đang chờ giáo viên chấm, bạn không cần gửi thêm.");
    }
}
