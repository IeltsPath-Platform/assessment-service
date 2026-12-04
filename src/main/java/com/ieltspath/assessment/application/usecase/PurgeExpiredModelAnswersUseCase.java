package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.ModelAnswerStore;
import com.ieltspath.assessment.config.SpeakingRecordingProperties;
import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.commonstorage.StorageException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.time.Instant;

/** Deletes examiner model answers after the same retention as the learners' recordings; a file already gone counts as deleted. */
@Service
public class PurgeExpiredModelAnswersUseCase {
    private static final Logger log = LoggerFactory.getLogger(PurgeExpiredModelAnswersUseCase.class);
    private static final int BATCH_SIZE = 100;

    private final ModelAnswerStore modelAnswers;
    private final ObjectStorage storage;
    private final SpeakingRecordingProperties properties;

    public PurgeExpiredModelAnswersUseCase(ModelAnswerStore modelAnswers, @Lazy ObjectStorage storage,
                                           SpeakingRecordingProperties properties) {
        this.modelAnswers = modelAnswers;
        this.storage = storage;
        this.properties = properties;
    }

    public int execute(Instant now) {
        var expired = modelAnswers.findExpired(now.minusSeconds(properties.getRetentionDays() * 86_400L), BATCH_SIZE);
        int deleted = 0;
        for (var answer : expired) {
            try {
                try {
                    storage.delete(properties.getBucket(), answer.objectKey());
                } catch (StorageException failure) {
                    if (failure.reason() != StorageException.Reason.NOT_FOUND) throw failure;
                }
                modelAnswers.markDeleted(answer.id(), now);
                deleted++;
            } catch (RuntimeException failure) {
                log.warn("Could not purge an expired model answer");
            }
        }
        return deleted;
    }
}
