package com.ieltspath.assessment.api.dto.response;

/** {@code created} is false when the learner's exam that was already open, or this same request's, was returned. */
public record StartMockAttemptResponse(boolean created, AssessmentAttemptResponse attempt) {}