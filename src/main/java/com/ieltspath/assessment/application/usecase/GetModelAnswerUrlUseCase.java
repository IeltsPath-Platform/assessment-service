package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.application.service.ModelAnswerKeys;
import com.ieltspath.assessment.config.SpeakingRecordingProperties;
import com.ieltspath.assessment.domain.exception.AssessmentAccessDeniedException;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.commonstorage.ObjectStorage;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;

/**
 * A short-lived URL to listen to an examiner's model answer. The examiner who holds the job may play back what they recorded
 * (by key, which must be one of theirs); the learner may play the model answer of one question of their own finished review. The
 * URL is never stored or logged.
 */
@Service
public class GetModelAnswerUrlUseCase {
    private static final String GONE = "Giọng mẫu này đã hết thời gian lưu.";

    private final HumanReviewStore reviews;
    private final ObjectStorage storage;
    private final SpeakingRecordingProperties properties;

    public GetModelAnswerUrlUseCase(HumanReviewStore reviews, @Lazy ObjectStorage storage, SpeakingRecordingProperties properties) {
        this.reviews = reviews;
        this.storage = storage;
        this.properties = properties;
    }

    public GetSpeakingRecordingUrlUseCase.RecordingUrlResult forExaminer(UUID examinerId, UUID jobId, String key) {
        if (reviews.recordingFor(jobId, examinerId, 0).isEmpty()) {
            throw new AssessmentAccessDeniedException("Vui lòng nhận bài chấm trước khi nghe giọng mẫu.");
        }
        if (!ModelAnswerKeys.isOwnedBy(key, examinerId)) {
            throw new AssessmentNotFoundException("Không tìm thấy giọng mẫu.");
        }
        return sign(key);
    }

    public GetSpeakingRecordingUrlUseCase.RecordingUrlResult forLearner(UUID learnerId, UUID reviewId, int index) {
        HumanReviewStore.ReviewResult review = reviews.find(reviewId, learnerId)
                .orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy yêu cầu chấm bài bởi giáo viên."));
        String key = "DONE".equals(review.status()) ? modelAnswerKey(review.speakingDetail(), index) : null;
        if (!ModelAnswerKeys.isModelAnswerKey(key)) {
            throw new AssessmentNotFoundException("Giáo viên chưa thu giọng mẫu cho câu này.");
        }
        if (!storage.exists(properties.getBucket(), key)) throw new AssessmentNotFoundException(GONE);
        return sign(key);
    }

    private static String modelAnswerKey(JsonNode detail, int index) {
        if (detail == null) return null;
        for (JsonNode question : detail.path("questions")) {
            if (question.path("recordingIndex").asInt(-1) == index) return question.path("modelAnswerAudio").asText(null);
        }
        return null;
    }

    private GetSpeakingRecordingUrlUseCase.RecordingUrlResult sign(String key) {
        int ttl = properties.getRecordingUrlTtlSeconds();
        String url = storage.signedDownloadUrl(properties.getBucket(), key, Duration.ofSeconds(ttl));
        return new GetSpeakingRecordingUrlUseCase.RecordingUrlResult(url, ttl);
    }
}
