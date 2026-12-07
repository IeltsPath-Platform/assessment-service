package com.ieltspath.assessment.api.dto.request;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record StartMockAttemptRequest(@NotNull UUID packageVersionId) {}
