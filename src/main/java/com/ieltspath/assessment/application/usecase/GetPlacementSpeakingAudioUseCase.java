package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.MockExaminerStore;
import com.ieltspath.assessment.application.port.TestExaminerReviewStore;
import com.ieltspath.assessment.application.service.PracticeRecordingKeys;
import com.ieltspath.assessment.config.SpeakingRecordingProperties;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.commonstorage.ObjectStorage;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;

/**
 * The audio of a test's Speaking review that an examiner finished, for the learner who took the test: their own answers, to
 * hear them again at the moments the examiner's notes point to, and the model answers the examiner recorded. Only the owner
 * of the attempt gets a URL, and an answer's key must be one of that learner's exam recordings before it is signed. The URL is
 * short-lived and never stored or logged. No transaction is held: the reads are single statements and the storage check is
 * an HTTP call.
 */
@Service
public class GetPlacementSpeakingAudioUseCase {
    private static final String NO_REVIEW = "Không tìm thấy bài chấm Speaking của giáo viên cho bài thi này.";
    private static final String NO_RECORDING = "Không tìm thấy bản ghi âm của câu này.";
    private static final String EXPIRED = "Bản ghi âm này đã hết thời gian lưu nên không nghe lại được.";

    private final TestExaminerReviewStore reviews;
    private final MockExaminerStore mockReviews;
    private final GetModelAnswerUrlUseCase modelAnswers;
    private final ObjectStorage storage;
    private final SpeakingRecordingProperties properties;

    public GetPlacementSpeakingAudioUseCase(TestExaminerReviewStore reviews, MockExaminerStore mockReviews,
                                            GetModelAnswerUrlUseCase modelAnswers, @Lazy ObjectStorage storage,
                                            SpeakingRecordingProperties properties) {
        this.reviews = reviews;
        this.mockReviews = mockReviews;
        this.modelAnswers = modelAnswers;
        this.storage = storage;
        this.properties = properties;
    }

    public GetSpeakingRecordingUrlUseCase.RecordingUrlResult recording(UUID learnerId, UUID attemptId, int index) {
        UUID reviewId = finishedSpeakingReview(learnerId, attemptId);
        String key = reviews.recordingKey(reviewId, index).or(() -> mockReviews.recordingKey(reviewId, index))
                .orElseThrow(() -> new AssessmentNotFoundException(NO_RECORDING));
        if (!PracticeRecordingKeys.isExamRecordingOwnedBy(key, learnerId)) throw new AssessmentNotFoundException(NO_RECORDING);
        if (!storage.exists(properties.getBucket(), key)) throw new AssessmentNotFoundException(EXPIRED);
        int ttl = properties.getRecordingUrlTtlSeconds();
        return new GetSpeakingRecordingUrlUseCase.RecordingUrlResult(
                storage.signedDownloadUrl(properties.getBucket(), key, Duration.ofSeconds(ttl)), ttl);
    }

    public GetSpeakingRecordingUrlUseCase.RecordingUrlResult modelAnswer(UUID learnerId, UUID attemptId, int index) {
        return modelAnswers.forLearner(learnerId, finishedSpeakingReview(learnerId, attemptId), index);
    }

    /**
     * A placement test's review is the learner's by its own row. A mock exam's review carries no learner: ownership is then
     * proven by the recording key being the caller's, and by the model answer lookup asking for the caller's review.
     */
    private UUID finishedSpeakingReview(UUID learnerId, UUID attemptId) {
        return reviews.forAttempt(attemptId).stream()
                .filter(review -> "SPEAKING".equals(review.skill()) && review.done() && learnerId.equals(review.learnerId()))
                .map(TestExaminerReviewStore.Review::reviewId).findFirst()
                .or(() -> mockReviews.reviews(attemptId).stream()
                        .filter(review -> "SPEAKING".equals(review.skill()) && "COMPLETED".equals(review.jobStatus()))
                        .map(MockExaminerStore.Review::reviewSubmissionId).findFirst())
                .orElseThrow(() -> new AssessmentNotFoundException(NO_REVIEW));
    }
}
