package com.ieltspath.assessment.api.controller;

import com.ieltspath.assessment.api.dto.response.PlacementResultResponse;
import com.ieltspath.assessment.application.usecase.GetMockResultUseCase;
import com.ieltspath.assessment.application.usecase.GetPlacementSpeakingAudioUseCase;
import com.ieltspath.assessment.application.usecase.GetSpeakingRecordingUrlUseCase;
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
    private final GetPlacementSpeakingAudioUseCase speakingAudio;

    @GetMapping
    public PlacementResultResponse get(@PathVariable("attemptId") UUID attemptId) {
        return PlacementResultResponse.from(getMockResult.execute(currentUser.requireUserId(), attemptId));
    }

    /** A short-lived URL to listen again to one Speaking answer an examiner graded, beside the examiner's notes on it. */
    @GetMapping("/recordings/{index}/url")
    public GetSpeakingRecordingUrlUseCase.RecordingUrlResult recordingUrl(@PathVariable("attemptId") UUID attemptId,
                                                                          @PathVariable("index") int index) {
        return speakingAudio.recording(currentUser.requireUserId(), attemptId, index);
    }

    /** A short-lived URL to the model answer the examiner recorded for one Speaking question. */
    @GetMapping("/model-answers/{index}/url")
    public GetSpeakingRecordingUrlUseCase.RecordingUrlResult modelAnswerUrl(@PathVariable("attemptId") UUID attemptId,
                                                                            @PathVariable("index") int index) {
        return speakingAudio.modelAnswer(currentUser.requireUserId(), attemptId, index);
    }
}
