package com.ieltspath.assessment.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.api.dto.request.CreateHumanReviewRequest;
import com.ieltspath.assessment.api.dto.response.HumanReviewResponse;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.application.service.HumanReviewService;
import com.ieltspath.assessment.application.usecase.GetModelAnswerUrlUseCase;
import com.ieltspath.assessment.application.usecase.GetSpeakingRecordingUrlUseCase;
import com.ieltspath.assessment.domain.exception.AssessmentAccessDeniedException;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;

@RestController
public class InternalHumanReviewController {
    private final HumanReviewService reviews;
    private final CurrentUserProvider currentUser;
    private final GetModelAnswerUrlUseCase modelAnswerUrl;
    private final ObjectMapper json;

    public InternalHumanReviewController(HumanReviewService reviews, CurrentUserProvider currentUser,
                                         GetModelAnswerUrlUseCase modelAnswerUrl, ObjectMapper json) {
        this.reviews = reviews;
        this.currentUser = currentUser;
        this.modelAnswerUrl = modelAnswerUrl;
        this.json = json;
    }

    @PostMapping("/internal/assessments/human-reviews")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.ACCEPTED)
    public HumanReviewResponse create(@Valid @RequestBody CreateHumanReviewRequest request) {
        UUID learnerId = currentUser.requireUserId();
        if (request.learnerId() != null && !learnerId.equals(request.learnerId())) {
            throw new AssessmentAccessDeniedException("Chỉ có thể yêu cầu chấm bài cho chính tài khoản đang đăng nhập.");
        }
        // A Writing review accepts an empty list but the table wants NULL there, so an empty list is stored as none.
        JsonNode recordings = request.recordings() == null || request.recordings().isEmpty()
                ? null : json.valueToTree(request.recordings());
        HumanReviewStore.Review review = reviews.create(new HumanReviewStore.CreateReview(request.requestId(),
                learnerId, request.sourceSubmissionId(), request.source().name(), request.resolvedSkill(), request.task(),
                request.promptSnapshot(), request.essay(), request.rubricOrNull(), recordings, request.examinerId(),
                request.systemReason()));
        return HumanReviewResponse.created(review, request.systemReason() != null);
    }

    /** The learner gives up a late review whose examiner can no longer be changed; Learning then gives the credit back. */
    @PostMapping("/internal/assessments/human-reviews/{reviewSubmissionId}/cancel")
    public HumanReviewResponse cancel(@PathVariable("reviewSubmissionId") UUID reviewSubmissionId) {
        return HumanReviewResponse.result(reviews.cancel(reviewSubmissionId, currentUser.requireUserId()));
    }

    /** A short-lived URL to the examiner's recorded model answer for one question of the learner's own finished review. */
    @GetMapping("/internal/assessments/human-reviews/{reviewSubmissionId}/model-answers/{index}/url")
    public GetSpeakingRecordingUrlUseCase.RecordingUrlResult modelAnswerUrl(
            @PathVariable("reviewSubmissionId") UUID reviewSubmissionId, @PathVariable("index") int index) {
        return modelAnswerUrl.forLearner(currentUser.requireUserId(), reviewSubmissionId, index);
    }

    @GetMapping("/internal/assessments/human-reviews/{reviewSubmissionId}")
    public HumanReviewResponse get(@PathVariable("reviewSubmissionId") UUID reviewSubmissionId) {
        return HumanReviewResponse.result(reviews.get(reviewSubmissionId, currentUser.requireUserId()));
    }
}
