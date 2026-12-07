package com.ieltspath.assessment.domain.exception;

public class MockLimitReachedException extends AssessmentDomainException {
    public MockLimitReachedException(int limit) {
        super("Bạn đã dùng hết " + limit + " lượt thi thử trong 24 giờ qua. Hãy thử lại sau.");
    }
}
