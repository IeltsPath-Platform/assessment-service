package com.ieltspath.assessment.api.dto.response;

import com.ieltspath.assessment.application.usecase.MockAttemptCreator;

/**
 * {@code outcome}: {@code CREATED} for a new exam, {@code REPLAYED} when this same request had opened it before,
 * {@code ALREADY_OPEN} when the learner already had another exam running and that one is returned.
 */
public record StartMockAttemptResponse(MockAttemptCreator.Outcome outcome, AssessmentAttemptResponse attempt) {}