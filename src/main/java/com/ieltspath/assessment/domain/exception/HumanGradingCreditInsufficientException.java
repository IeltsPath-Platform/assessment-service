package com.ieltspath.assessment.domain.exception;

public class HumanGradingCreditInsufficientException extends AssessmentDomainException {
    public HumanGradingCreditInsufficientException() {
        super("Hôm nay bạn đã dùng hết lượt chấm bài bởi giáo viên. Lượt mới có lại vào ngày mai.");
    }
}
