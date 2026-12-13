package com.ieltspath.assessment.api.controller;

import com.ieltspath.assessment.application.usecase.GetPlacementHistoryUseCase;
import com.ieltspath.commonsecurity.authorization.LearnerOnly;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The learner's submitted mock exams, for the submission history. */
@RestController
@RequestMapping("/api/assessments/attempts/mock/history")
@LearnerOnly
public class MockHistoryController {
    private final CurrentUserProvider currentUser;
    private final GetPlacementHistoryUseCase history;

    public MockHistoryController(CurrentUserProvider currentUser, GetPlacementHistoryUseCase history) {
        this.currentUser = currentUser;
        this.history = history;
    }

    @GetMapping
    public GetPlacementHistoryUseCase.Page history(@RequestParam(name = "page", defaultValue = "0") int page,
                                                   @RequestParam(name = "size", defaultValue = "10") int size) {
        return history.mockExams(currentUser.requireUserId(), page, size);
    }
}
