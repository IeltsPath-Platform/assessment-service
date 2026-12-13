package com.ieltspath.assessment.domain.exception;

/** A submitted attempt no longer holds every question its parts were published with, so it cannot be shown as it was. */
public class AttemptNotRebuildableException extends AssessmentDomainException {
    public AttemptNotRebuildableException() {
        super("Không thể dựng lại lượt làm bài.");
    }
}
