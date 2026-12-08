package com.ieltspath.assessment.api.dto.request;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/** {@code requestId} names the start: a repeat of it returns the attempt it opened. */
public record StartMockAttemptRequest(@NotNull UUID requestId, @NotNull UUID packageVersionId) {}