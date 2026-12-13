package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.config.SpeakingRecordingProperties;
import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.commonstorage.StoredObject;
import com.ieltspath.commonstorage.UploadRejectedException;
import com.ieltspath.commonstorage.key.ObjectKeys;
import com.ieltspath.commonstorage.upload.ContentTypes;
import com.ieltspath.commonstorage.upload.UploadPolicy;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class UploadSpeakingRecordingUseCase {
    static final long MAX_BYTES = 5L * 1024 * 1024;
    /** The Speaking grader reads WAV only, so no other recording format is accepted. */
    private static final UploadPolicy POLICY = UploadPolicy.of(MAX_BYTES, "audio/wav");

    private final ObjectStorage storage;
    private final SpeakingRecordingProperties properties;

    public UploadSpeakingRecordingUseCase(@Lazy ObjectStorage storage, SpeakingRecordingProperties properties) {
        this.storage = storage;
        this.properties = properties;
    }

    public RecordingResult execute(UUID userId, String declaredContentType, byte[] content) {
        String contentType;
        try {
            contentType = POLICY.check(content, declaredContentType);
        } catch (UploadRejectedException rejected) {
            if (rejected.reason() == UploadRejectedException.Reason.TYPE_NOT_ALLOWED) {
                throw new InvalidAssessmentStateException("Bản ghi âm Speaking phải ở định dạng WAV.");
            }
            throw rejected;
        }
        String key = ObjectKeys.forUser("speaking", userId, ContentTypes.extensionFor(contentType));
        StoredObject stored = storage.put(properties.getBucket(), key, content, contentType);
        return new RecordingResult(stored.key(), stored.contentType(), stored.sizeBytes());
    }

    public record RecordingResult(String mediaReference, String contentType, long sizeBytes) { }
}
