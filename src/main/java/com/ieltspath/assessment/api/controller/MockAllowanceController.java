package com.ieltspath.assessment.api.controller;

import com.ieltspath.assessment.api.dto.response.MockAllowanceResponse;
import com.ieltspath.assessment.application.usecase.GetMockAllowanceUseCase;
import com.ieltspath.commonsecurity.authorization.LearnerOnly;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** How many mock exams the learner may still start in the current 24 hours, and when a slot comes back. */
@RestController
@RequestMapping("/api/assessments/mock-exams/allowance")
@RequiredArgsConstructor
@LearnerOnly
public class MockAllowanceController {
    private final CurrentUserProvider currentUser;
    private final GetMockAllowanceUseCase getAllowance;

    @GetMapping
    public MockAllowanceResponse get() {
        return MockAllowanceResponse.from(getAllowance.execute(currentUser.requireUserId()));
    }
}
