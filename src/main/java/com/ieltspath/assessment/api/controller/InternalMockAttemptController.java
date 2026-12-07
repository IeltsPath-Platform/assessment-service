package com.ieltspath.assessment.api.controller;

import com.ieltspath.assessment.api.dto.request.StartMockAttemptRequest;
import com.ieltspath.assessment.api.dto.response.AssessmentAttemptResponse;
import com.ieltspath.assessment.application.usecase.StartMockAttemptUseCase;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service: Learning starts a mock exam here once the learner's fee is taken. The Gateway denies
 * {@code /internal/**} to clients, so a learner cannot start one without paying.
 */
@RestController
public class InternalMockAttemptController {
    private final CurrentUserProvider currentUser;
    private final StartMockAttemptUseCase start;

    public InternalMockAttemptController(CurrentUserProvider currentUser, StartMockAttemptUseCase start) {
        this.currentUser = currentUser;
        this.start = start;
    }

    @PostMapping("/internal/assessments/mock-attempts")
    @ResponseStatus(HttpStatus.CREATED)
    public AssessmentAttemptResponse start(@Valid @RequestBody StartMockAttemptRequest request) {
        return AssessmentAttemptResponse.from(start.execute(currentUser.requireUserId(), request.packageVersionId()));
    }
}
