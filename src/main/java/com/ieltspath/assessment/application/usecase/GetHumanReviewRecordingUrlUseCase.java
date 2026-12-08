package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.config.SpeakingRecordingProperties;
import com.ieltspath.assessment.domain.exception.AssessmentAccessDeniedException;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.application.service.PracticeRecordingKeys;
import com.ieltspath.commonstorage.ObjectStorage;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.UUID;

/**
 * A short-lived URL to listen to one answer of a Speaking review. Only the examiner who holds the job gets it, and the
 * storage key is checked to belong to the learner who made the review before it is signed; the URL is never stored or logged.
 */
@Service
public class GetHumanReviewRecordingUrlUseCase {
    private final HumanReviewStore reviews;
    private final ObjectStorage storage;
    private final SpeakingRecordingProperties properties;

    public GetHumanReviewRecordingUrlUseCase(HumanReviewStore reviews, @Lazy ObjectStorage storage,
                                             SpeakingRecordingProperties properties) {
        this.reviews = reviews;
        this.storage = storage;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public GetSpeakingRecordingUrlUseCase.RecordingUrlResult execute(UUID examinerId, UUID jobId, int index) {
        if (!"SPEAKING".equals(reviews.skillOf(jobId).orElse(null))) {
            throw new AssessmentNotFoundException("Không tìm thấy bản ghi âm cần chấm.");
        }
        HumanReviewStore.Recording recording = reviews.recordingFor(jobId, examinerId, index)
                .orElseThrow(() -> new AssessmentAccessDeniedException("Vui lòng nhận bài chấm trước khi nghe bản ghi âm."));
        if (!PracticeRecordingKeys.isOwnedBy(recording.objectKey(), recording.learnerId())
                && !PracticeRecordingKeys.isExamRecordingOwnedBy(recording.objectKey(), recording.learnerId())) {
            throw new AssessmentNotFoundException("Không tìm thấy bản ghi âm cần chấm.");
        }
        int ttl = properties.getRecordingUrlTtlSeconds();
        String url = storage.signedDownloadUrl(properties.getBucket(), recording.objectKey(), Duration.ofSeconds(ttl));
        return new GetSpeakingRecordingUrlUseCase.RecordingUrlResult(url, ttl);
    }
}
