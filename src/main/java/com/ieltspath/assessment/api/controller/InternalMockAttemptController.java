package com.ieltspath.assessment.api.controller;

import com.ieltspath.assessment.api.dto.request.StartMockAttemptRequest;
import com.ieltspath.assessment.api.dto.response.AssessmentAttemptResponse;
import com.ieltspath.assessment.api.dto.response.MockAttemptEligibilityResponse;
import com.ieltspath.assessment.api.dto.response.StartMockAttemptResponse;
import com.ieltspath.assessment.application.usecase.StartMockAttemptUseCase;
import com.ieltspath.assessment.application.usecase.VoidMockAttemptUseCase;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service: Learning starts a mock exam here once the learner's fee is taken. The Gateway denies
 * {@code /internal/**} to clients, so a learner cannot start one without paying.
 */
@RestController
public class InternalMockAttemptController {
    private final CurrentUserProvider currentUser;
    private final StartMockAttemptUseCase start;
    private final VoidMockAttemptUseCase voidAttempt;

    public InternalMockAttemptController(CurrentUserProvider currentUser, StartMockAttemptUseCase start,
                                         VoidMockAttemptUseCase voidAttempt) {
        this.currentUser = currentUser;
        this.start = start;
        this.voidAttempt = voidAttempt;
    }

    @PostMapping("/internal/assessments/mock-attempts")
    public StartMockAttemptResponse start(@Valid @RequestBody StartMockAttemptRequest request) {
        var started = start.execute(currentUser.requireUserId(), request.requestId(), request.packageVersionId());
        return new StartMockAttemptResponse(started.outcome(), AssessmentAttemptResponse.from(started.attempt()));
    }

    /** Asked before the learner pays: refuses what a start would refuse, or names the exam already open. */
    @GetMapping("/internal/assessments/mock-attempts/eligibility")
    public MockAttemptEligibilityResponse eligibility(@RequestParam("packageVersionId") java.util.UUID packageVersionId) {
        return new MockAttemptEligibilityResponse(
                start.check(currentUser.requireUserId(), packageVersionId).openAttemptId());
    }

    /** Learning gives a graded-in-error exam back: the attempt stops counting against the learner's limit. */
    @PostMapping("/internal/assessments/mock-attempts/{attemptId}/void")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void voidAttempt(@PathVariable("attemptId") java.util.UUID attemptId) {
        voidAttempt.execute(currentUser.requireUserId(), attemptId);
    }
}