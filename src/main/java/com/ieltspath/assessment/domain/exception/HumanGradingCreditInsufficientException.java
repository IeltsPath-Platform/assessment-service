package com.ieltspath.assessment.domain.exception;

public class HumanGradingCreditInsufficientException extends AssessmentDomainException {
    public HumanGradingCreditInsufficientException() {
        super("Bạn không đủ lượt chấm bài bởi giáo viên. Vui lòng mua thêm lượt để tiếp tục.");
    }
}
