package com.ieltspath.assessment.application.exception;

/** A complete local name projection is required before filtering or sorting examiner quality. */
public class StaffDirectoryUnavailableException extends RuntimeException {
    public StaffDirectoryUnavailableException() {
        super("Danh sách tên giám khảo đang được đồng bộ. Vui lòng thử lại sau.");
    }
}
