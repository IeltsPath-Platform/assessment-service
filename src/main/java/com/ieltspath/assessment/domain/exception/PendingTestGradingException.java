package com.ieltspath.assessment.domain.exception;

public final class PendingTestGradingException extends AssessmentDomainException {
    public enum Reason { RESULT_PENDING_EXAMINER, COURSE_TEST_PENDING }
    private final Reason reason;
    public PendingTestGradingException(Reason reason) {
        super(reason == Reason.COURSE_TEST_PENDING
                ? "Bài thi cuối khóa trước đang chờ giáo viên chấm. Bạn xem kết quả khi chấm xong."
                : "Bài đã nộp và đang chờ giáo viên chấm. Kết quả hiện khi chấm xong.");
        this.reason=reason;
    }
    public Reason reason() { return reason; }
}
