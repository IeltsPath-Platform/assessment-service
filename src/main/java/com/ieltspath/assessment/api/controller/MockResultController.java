package com.ieltspath.assessment.api.controller;

import com.ieltspath.assessment.api.dto.response.PlacementResultResponse;
import com.ieltspath.assessment.application.usecase.GetMockResultUseCase;
import com.ieltspath.commonsecurity.authorization.LearnerOnly;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** The graded mock exam in the placement report shape; 404 until grading has completed. */
@RestController
@RequestMapping("/api/assessments/attempts/{attemptId}/mock-result")
@RequiredArgsConstructor
@LearnerOnly
public class MockResultController {
    private final CurrentUserProvider currentUser;
    private final GetMockResultUseCase getMockResult;

    @GetMapping
    public PlacementResultResponse get(@PathVariable("attemptId") UUID attemptId) {
        return PlacementResultResponse.from(getMockResult.execute(currentUser.requireUserId(), attemptId));
    }
}
