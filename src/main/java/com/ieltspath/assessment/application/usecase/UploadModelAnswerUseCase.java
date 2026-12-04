package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.application.port.ModelAnswerStore;
import com.ieltspath.assessment.application.service.ModelAnswerKeys;
import com.ieltspath.assessment.config.SpeakingRecordingProperties;
import com.ieltspath.assessment.domain.exception.AssessmentAccessDeniedException;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.commonstorage.StoredObject;
import com.ieltspath.commonstorage.key.ObjectKeys;
import com.ieltspath.commonstorage.upload.ContentTypes;
import com.ieltspath.commonstorage.upload.UploadPolicy;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Stores the audio an examiner records as "a better way to say it" for one question of a Speaking review. Only the examiner who
 * holds the job may upload; the key is returned and goes into the review's detail, and nobody else can write a key there.
 */
@Service
public class UploadModelAnswerUseCase {
    static final long MAX_BYTES = 3L * 1024 * 1024;
    private static final UploadPolicy POLICY = UploadPolicy.of(MAX_BYTES, "audio/webm", "audio/mp4", "audio/ogg");

    private final HumanReviewStore reviews;
    private final ModelAnswerStore modelAnswers;
    private final ObjectStorage storage;
    private final SpeakingRecordingProperties properties;

    public UploadModelAnswerUseCase(HumanReviewStore reviews, ModelAnswerStore modelAnswers, @Lazy ObjectStorage storage,
                                    SpeakingRecordingProperties properties) {
        this.reviews = reviews;
        this.modelAnswers = modelAnswers;
        this.storage = storage;
        this.properties = properties;
    }

    public ModelAnswerResult execute(UUID examinerId, UUID jobId, String declaredContentType, byte[] content) {
        if (!"SPEAKING".equals(reviews.skillOf(jobId).orElse(null))) {
            throw new AssessmentNotFoundException("Không tìm thấy bản ghi âm cần chấm.");
        }
        // Holding the job is what lets an examiner add anything to it; the first recording is enough to show that.
        if (reviews.recordingFor(jobId, examinerId, 0).isEmpty()) {
            throw new AssessmentAccessDeniedException("Vui lòng nhận bài chấm trước khi thu giọng mẫu.");
        }
        String contentType = POLICY.check(content, declaredContentType);
        String key = ObjectKeys.forUser(ModelAnswerKeys.PREFIX, examinerId, ContentTypes.extensionFor(contentType));
        StoredObject stored = storage.put(properties.getBucket(), key, content, contentType);
        modelAnswers.record(examinerId, stored.key());
        return new ModelAnswerResult(stored.key(), stored.contentType(), stored.sizeBytes());
    }

    public record ModelAnswerResult(String mediaReference, String contentType, long sizeBytes) { }
}
