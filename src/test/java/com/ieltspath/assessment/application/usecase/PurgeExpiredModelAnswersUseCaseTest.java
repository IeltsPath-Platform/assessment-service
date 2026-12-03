package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.ModelAnswerStore;
import com.ieltspath.assessment.config.SpeakingRecordingProperties;
import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.commonstorage.StorageException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class PurgeExpiredModelAnswersUseCaseTest {
    private final ModelAnswerStore answers = mock(ModelAnswerStore.class);
    private final ObjectStorage storage = mock(ObjectStorage.class);
    private final PurgeExpiredModelAnswersUseCase useCase = new PurgeExpiredModelAnswersUseCase(
            answers, storage, new SpeakingRecordingProperties("speaking-recordings", 90, 900));

    @Test
    void deletesDueFilesTreatsAMissingFileAsGoneAndLeavesAFailedDeleteForTheNextRun() {
        Instant now = Instant.parse("2026-12-03T00:00:00Z");
        var good = expired("a");
        var missing = expired("b");
        var failing = expired("c");
        when(answers.findExpired(now.minusSeconds(90L * 86_400), 100)).thenReturn(List.of(good, missing, failing));
        doThrow(new StorageException("delete", StorageException.Reason.NOT_FOUND, 404, false, "x")).when(storage).delete("speaking-recordings", missing.objectKey());
        doThrow(new IllegalStateException("storage unavailable")).when(storage).delete("speaking-recordings", failing.objectKey());

        assertEquals(2, useCase.execute(now));

        verify(answers).markDeleted(good.id(), now);
        verify(answers).markDeleted(missing.id(), now);
        verify(answers, never()).markDeleted(failing.id(), now);
    }

    private static ModelAnswerStore.Expired expired(String name) {
        UUID examiner = UUID.randomUUID();
        return new ModelAnswerStore.Expired(UUID.randomUUID(), examiner, "model-answer/" + examiner + "/" + name + ".webm");
    }
}
