package com.ieltspath.assessment.api.controller;

import com.ieltspath.assessment.api.dto.request.ChooseExaminerRequest;
import com.ieltspath.assessment.application.usecase.MockExaminerUseCase;
import com.ieltspath.assessment.domain.vo.Skill;
import com.ieltspath.commonsecurity.authorization.LearnerOnly;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** The learner's requests to have an examiner grade a mock exam's Writing or Speaking. */
@RestController
@RequestMapping("/api/assessments/attempts/{attemptId}/mock-examiner")
@RequiredArgsConstructor
@LearnerOnly
public class MockExaminerController {
    private final CurrentUserProvider currentUser;
    private final MockExaminerUseCase examiner;

    @GetMapping
    public MockExaminerUseCase.Overview get(@PathVariable("attemptId") UUID attemptId) {
        return examiner.overview(currentUser.requireUserId(), attemptId);
    }

    @PostMapping("/{skill}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public MockExaminerUseCase.Overview request(@PathVariable("attemptId") UUID attemptId,
                                                @PathVariable("skill") Skill skill,
                                                @Valid @RequestBody ChooseExaminerRequest request) {
        return examiner.request(currentUser.requireUserId(), attemptId, skill, request.examinerId());
    }

    @PostMapping("/{skill}/cancel")
    public MockExaminerUseCase.Overview cancel(@PathVariable("attemptId") UUID attemptId,
                                               @PathVariable("skill") Skill skill) {
        return examiner.cancel(currentUser.requireUserId(), attemptId, skill);
    }
}
