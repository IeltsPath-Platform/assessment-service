package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.command.CreateLearnerSubmissionCommand;
import com.ieltspath.assessment.application.result.LearnerSubmissionResult;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.entity.LearnerSubmission;
import com.ieltspath.assessment.domain.exception.AssessmentAccessDeniedException;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.ieltspath.assessment.domain.repository.LearnerSubmissionRepository;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.SubmissionStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * The database half of {@link CreateLearnerSubmissionUseCase}. It runs in its own transaction so that the use case can
 * check the recording in object storage first, without a connection held open during that call.
 */
@Service
public class LearnerSubmissionRecorder {
    private final LearnerSubmissionRepository submissions;
    private final AttemptItemRepository items;
    private final AttemptSectionRepository sections;
    private final AssessmentAttemptRepository attempts;
    private final MockExamProgress mockProgress;
    private final ObjectMapper json;

    public LearnerSubmissionRecorder(LearnerSubmissionRepository submissions, AttemptItemRepository items,
                                     AttemptSectionRepository sections, AssessmentAttemptRepository attempts,
                                     MockExamProgress mockProgress, ObjectMapper json) {
        this.submissions = submissions;
        this.items = items;
        this.sections = sections;
        this.attempts = attempts;
        this.mockProgress = mockProgress;
        this.json = json;
    }

    @Transactional
    public LearnerSubmissionResult record(CreateLearnerSubmissionCommand c) {
        var existing = submissions.findByUserIdAndSubmissionKey(c.userId(), c.submissionKey());
        if (c.attemptItemId() != null) {
            var item = items.findById(c.attemptItemId()).orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy câu hỏi trong lượt làm bài."));
            var section = sections.findById(item.attemptSectionId()).orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy phần thi trong lượt làm bài."));
            var attempt = attempts.findByIdAndUserId(section.attemptId(), c.userId()).orElseThrow(() -> new AssessmentAccessDeniedException("Câu hỏi này không thuộc lượt làm bài của bạn."));
            // A repeat of a submission already taken is answered as it was, whatever state the attempt is in now.
            if (existing.isEmpty()) {
                requireAcceptable(c, attempt, section);
            }
        }
        var s = existing.orElseGet(() -> submissions.save(new LearnerSubmission(UUID.randomUUID(), c.userId(), c.attemptItemId(),
                c.promptSnapshot(), c.skill(), c.textPayload(), c.audioReference(), SubmissionStatus.SUBMITTED,
                c.submissionKey(), Instant.now())));
        return new LearnerSubmissionResult(s.id(), s.userId(), s.attemptItemId(), s.skill(), s.status(), s.submissionKey(), s.submittedAt());
    }

    private void requireAcceptable(CreateLearnerSubmissionCommand c, AssessmentAttempt attempt, AttemptSection section) {
        AttemptType type = attempt.getAttemptType();
        if (type == AttemptType.PLACEMENT && attempt.getStatus() != AttemptStatus.IN_PROGRESS) {
            throw new InvalidAssessmentStateException("Bài kiểm tra đầu vào đã kết thúc nên không nhận thêm bài nộp.");
        }
        if ((type == AttemptType.PLACEMENT || type == AttemptType.MOCK) && !c.skill().name().equals(skillOf(section))) {
            throw new InvalidAssessmentStateException("Bài nộp không khớp với kỹ năng của phần thi này.");
        }
        if (type == AttemptType.MOCK) {
            requireMockSkillOpen(attempt, section);
        }
    }

    /**
     * A mock exam takes no work after its skill has ended, whether the learner handed it in or the clock locked it. The
     * clock is brought up to date first, so a submission that arrives after the deadline and its grace is refused even
     * when nothing has read the exam since.
     */
    private void requireMockSkillOpen(AssessmentAttempt attempt, AttemptSection section) {
        boolean examEnded = mockProgress.advance(attempt, Instant.now());
        boolean skillEnded = sections.findById(section.id()).map(AttemptSection::completed).orElse(true);
        if (examEnded || attempt.getStatus() != AttemptStatus.IN_PROGRESS || skillEnded) {
            throw new InvalidAssessmentStateException("Phần thi này đã kết thúc nên không nhận thêm bài nộp.");
        }
    }

    /** The skill frozen into the section when the attempt started; null when the snapshot does not carry one. */
    private String skillOf(AttemptSection section) {
        try {
            String skill = json.readTree(section.snapshot()).path("skill").asText("");
            return skill.isEmpty() ? null : skill;
        } catch (JsonProcessingException unreadable) {
            return null;
        }
    }
}
