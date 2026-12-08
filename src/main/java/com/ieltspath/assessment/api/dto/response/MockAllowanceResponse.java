package com.ieltspath.assessment.api.dto.response;

import com.ieltspath.assessment.application.usecase.MockAttemptCreator;

import java.time.Instant;

/** {@code nextAt} is when the oldest counted attempt leaves the 24-hour window; null while a slot is free. */
public record MockAllowanceResponse(int limit, int used, int left, Instant nextAt) {
    public static MockAllowanceResponse from(MockAttemptCreator.Allowance allowance) {
        return new MockAllowanceResponse(allowance.limit(), allowance.used(), allowance.left(), allowance.nextAt());
    }
}
