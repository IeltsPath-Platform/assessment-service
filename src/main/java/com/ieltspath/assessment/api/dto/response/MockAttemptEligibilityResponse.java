package com.ieltspath.assessment.api.dto.response;

import java.util.UUID;

/** {@code openAttemptId} is the exam the learner already has running, or null when a new one may be started. */
public record MockAttemptEligibilityResponse(UUID openAttemptId) {}