package com.ieltspath.assessment.application.exception;

import java.util.List;

/**
 * The examiner's checklist of a short writing review does not judge every item of the review exactly once: an item is
 * missing, repeated or not one of the review's items.
 */
public class ChecklistIncompleteException extends RuntimeException {
    private final List<String> expectedCodes;

    public ChecklistIncompleteException(List<String> expectedCodes) {
        super("Cần chấm đạt hoặc chưa đạt cho tất cả các mục của danh sách kiểm tra, mỗi mục một lần.");
        this.expectedCodes = List.copyOf(expectedCodes);
    }

    public List<String> getExpectedCodes() {
        return expectedCodes;
    }
}
