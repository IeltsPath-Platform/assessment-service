package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.command.CreateLearnerSubmissionCommand;
import com.ieltspath.assessment.application.result.LearnerSubmissionResult;
import com.ieltspath.assessment.config.SpeakingRecordingProperties;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.assessment.domain.vo.Skill;
import com.ieltspath.commonstorage.ObjectStorage;
import com.ieltspath.commonstorage.key.InvalidObjectKeyException;
import com.ieltspath.commonstorage.key.ObjectKeys;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

/**
 * Deliberately not transactional: the recording is checked in object storage before a database connection is taken, and
 * {@link LearnerSubmissionRecorder} writes the submission in its own transaction.
 */
@Service
public class CreateLearnerSubmissionUseCase {
    private final ObjectStorage storage;
    private final SpeakingRecordingProperties speakingRecordings;
    private final LearnerSubmissionRecorder recorder;

    public CreateLearnerSubmissionUseCase(@Lazy ObjectStorage storage, SpeakingRecordingProperties speakingRecordings,
                                          LearnerSubmissionRecorder recorder) {
        this.storage = storage;
        this.speakingRecordings = speakingRecordings;
        this.recorder = recorder;
    }

    public LearnerSubmissionResult execute(CreateLearnerSubmissionCommand c) {
        if (c.skill() != Skill.WRITING && c.skill() != Skill.SPEAKING) throw new InvalidAssessmentStateException("Chỉ hỗ trợ nộp bài kỹ năng Writing hoặc Speaking.");
        if (c.skill() == Skill.SPEAKING
                && (c.audioReference() == null || c.textPayload() != null)) throw invalidRecording();
        if ((c.textPayload() == null) == (c.audioReference() == null)) throw new InvalidAssessmentStateException("Cần cung cấp đúng một nội dung bài viết hoặc tệp ghi âm.");
        if (c.skill() == Skill.SPEAKING) {
            String reference = c.audioReference();
            if (reference.startsWith("local-recording:")) throw invalidRecording();
            try {
                ObjectKeys.requireOwnedBy(reference, "speaking", c.userId());
            } catch (InvalidObjectKeyException invalidKey) {
                throw invalidRecording();
            }
            if (!storage.exists(speakingRecordings.getBucket(), reference)) throw invalidRecording();
        }
        return recorder.record(c);
    }

    private static InvalidAssessmentStateException invalidRecording() {
        return new InvalidAssessmentStateException("Bản ghi âm Speaking không hợp lệ hoặc không khả dụng.");
    }
}
