package com.ieltspath.assessment.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.api.dto.request.CompleteHumanReviewRequest;
import com.ieltspath.assessment.api.dto.response.HumanReviewDraftResponse;
import com.ieltspath.assessment.application.service.HumanReviewService;
import com.ieltspath.assessment.application.usecase.GetHumanReviewRecordingUrlUseCase;
import com.ieltspath.assessment.application.usecase.GetModelAnswerUrlUseCase;
import com.ieltspath.assessment.application.usecase.GetSpeakingRecordingUrlUseCase;
import com.ieltspath.assessment.application.usecase.UploadModelAnswerUseCase;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.UUID;

@RestController
@RequestMapping("/api/assessments/grading-jobs")
@PreAuthorize("hasRole('EXAMINER')")
public class HumanReviewGradingController {
    private final CurrentUserProvider currentUser;
    private final HumanReviewService reviews;
    private final GetHumanReviewRecordingUrlUseCase recordingUrl;
    private final UploadModelAnswerUseCase uploadModelAnswer;
    private final GetModelAnswerUrlUseCase modelAnswerUrl;
    private final ObjectMapper json;

    public HumanReviewGradingController(CurrentUserProvider currentUser, HumanReviewService reviews,
                                        GetHumanReviewRecordingUrlUseCase recordingUrl,
                                        UploadModelAnswerUseCase uploadModelAnswer, GetModelAnswerUrlUseCase modelAnswerUrl,
                                        ObjectMapper json) {
        this.currentUser = currentUser;
        this.reviews = reviews;
        this.recordingUrl = recordingUrl;
        this.uploadModelAnswer = uploadModelAnswer;
        this.modelAnswerUrl = modelAnswerUrl;
        this.json = json;
    }

    @PostMapping("/{jobId}/human-review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void complete(@PathVariable("jobId") UUID jobId,
                         @Valid @RequestBody CompleteHumanReviewRequest request) {
        JsonNode detail = request.speakingDetail() == null ? null : json.valueToTree(request.speakingDetail());
        reviews.complete(jobId, currentUser.requireUserId(), request.toCommand(detail));
    }

    /** A signed URL to listen to one answer of a Speaking review; only the examiner who holds the job gets it. */
    @GetMapping("/{jobId}/recordings/{index}/url")
    public GetSpeakingRecordingUrlUseCase.RecordingUrlResult recordingUrl(@PathVariable("jobId") UUID jobId,
                                                                          @PathVariable("index") int index) {
        return recordingUrl.execute(currentUser.requireUserId(), jobId, index);
    }

    /** Stores the examiner's recorded model answer for a question; the returned key goes into the review's detail. */
    @PostMapping(path = "/{jobId}/model-answers", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public UploadModelAnswerUseCase.ModelAnswerResult uploadModelAnswer(@PathVariable("jobId") UUID jobId,
                                                                        @RequestParam("file") @NotNull MultipartFile file)
            throws IOException {
        return uploadModelAnswer.execute(currentUser.requireUserId(), jobId, file.getContentType(), file.getBytes());
    }

    /** A signed URL to play back a model answer the examiner recorded; the key must be one of theirs. */
    @GetMapping("/{jobId}/model-answer-url")
    public GetSpeakingRecordingUrlUseCase.RecordingUrlResult modelAnswerUrl(@PathVariable("jobId") UUID jobId,
                                                                            @RequestParam("key") String key) {
        return modelAnswerUrl.forExaminer(currentUser.requireUserId(), jobId, key);
    }

    /** Saves the review being written; the body is a JSON object shaped like the final request, parts may be missing. */
    @PutMapping("/{jobId}/human-review/draft")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void saveDraft(@PathVariable("jobId") UUID jobId, @RequestBody JsonNode payload) {
        reviews.saveDraft(jobId, currentUser.requireUserId(), payload);
    }

    /** The saved draft of the examiner who claimed the job, or 204 when none was saved. */
    @GetMapping("/{jobId}/human-review/draft")
    public ResponseEntity<HumanReviewDraftResponse> draft(@PathVariable("jobId") UUID jobId) {
        return reviews.draft(jobId, currentUser.requireUserId())
                .map(draft -> ResponseEntity.ok(HumanReviewDraftResponse.from(draft)))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }
}
