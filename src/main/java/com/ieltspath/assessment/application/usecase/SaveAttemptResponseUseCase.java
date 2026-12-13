package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.command.SaveAttemptResponseCommand;
import com.ieltspath.assessment.application.result.AttemptResponseResult;
import com.ieltspath.assessment.domain.entity.AttemptResponse;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.assessment.domain.exception.RevisionConflictException;
import com.ieltspath.assessment.domain.exception.AttemptExpiredException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.repository.AttemptResponseRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.ElapsedTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class SaveAttemptResponseUseCase {

    private final AssessmentAttemptRepository attempts;
    private final AttemptItemRepository items;
    private final AttemptResponseRepository responses;
    private final AttemptSectionRepository sections;
    private final MockExamProgress mockProgress;

    public SaveAttemptResponseUseCase(
            AssessmentAttemptRepository attempts,
            AttemptItemRepository items,
            AttemptResponseRepository responses,
            AttemptSectionRepository sections,
            MockExamProgress mockProgress
    ) {
        this.attempts = attempts;
        this.items = items;
        this.responses = responses;
        this.sections = sections;
        this.mockProgress = mockProgress;
    }

    @Transactional
    public AttemptResponseResult execute(SaveAttemptResponseCommand command) {
        attempts.lockForChange(command.attemptId());
        var attempt = attempts.findByIdAndUserId(command.attemptId(), command.userId())
                .orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy lượt làm bài thi. Vui lòng kiểm tra lại."));
        // A mock exam may have run out of time since the learner's last request: lock what is due before saving.
        boolean examEnded = mockProgress.advance(attempt, Instant.now());
        if (examEnded || attempt.getStatus() != AttemptStatus.IN_PROGRESS) {
            throw new InvalidAssessmentStateException("Chỉ có thể lưu câu trả lời khi lượt làm bài đang diễn ra.");
        }
        if (attempt.isPastDeadline(Instant.now())) {
            throw new AttemptExpiredException();
        }

        var item = items.findByIdAndAttemptId(command.itemId(), command.attemptId())
                .orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy câu hỏi trong lượt làm bài."));
        var section = sections.findById(item.attemptSectionId());
        if (section.filter(AttemptSection::completed).isPresent()) {
            throw new InvalidAssessmentStateException("Phần thi của câu hỏi này đã được hoàn thành.");
        }
        // The skills of a mock exam open one after another; answering ahead would take time from a later one.
        if (attempt.getAttemptType() == AttemptType.MOCK
                && section.filter(found -> found.startedAt() == null).isPresent()) {
            throw new InvalidAssessmentStateException("Phần thi của câu hỏi này chưa mở.");
        }

        var oldResponse = responses.findByAttemptItemId(command.itemId());
        long currentRevision = oldResponse.map(AttemptResponse::revision).orElse(0L);
        if (currentRevision != command.expectedRevision()) {
            throw new RevisionConflictException("Dữ liệu câu trả lời đã thay đổi. Vui lòng tải lại.");
        }

        var response = new AttemptResponse(
                oldResponse.map(AttemptResponse::id).orElse(UUID.randomUUID()),
                command.itemId(),
                command.payload(),
                command.schemaVersion(),
                currentRevision + 1,
                Instant.now(),
                null,
                oldResponse.map(AttemptResponse::lockVersion).orElse(0L)
        );
        if (command.elapsedMs() != null) {
            items.recordElapsed(command.itemId(), ElapsedTime.clamp(command.elapsedMs()));
        }
        AttemptResponse saved = responses.save(response);
        return new AttemptResponseResult(
                saved.id(),
                saved.attemptItemId(),
                saved.payload(),
                saved.schemaVersion(),
                saved.revision(),
                saved.savedAt(),
                saved.submittedAt()
        );
    }
}
