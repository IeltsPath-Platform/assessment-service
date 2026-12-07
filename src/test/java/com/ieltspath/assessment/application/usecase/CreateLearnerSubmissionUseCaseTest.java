package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.command.CreateLearnerSubmissionCommand;
import com.ieltspath.assessment.config.SpeakingRecordingProperties;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.entity.LearnerSubmission;
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.domain.vo.AttemptScope;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.SubmissionStatus;
import java.time.Instant;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.ieltspath.assessment.domain.repository.LearnerSubmissionRepository;
import com.ieltspath.assessment.domain.vo.Skill;
import com.ieltspath.commonstorage.ObjectStorage;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CreateLearnerSubmissionUseCaseTest {
    private final LearnerSubmissionRepository submissions = mock(LearnerSubmissionRepository.class);
    private final ObjectStorage storage = mock(ObjectStorage.class);
    private final UUID userId = UUID.randomUUID();
    private final AttemptItemRepository items = mock(AttemptItemRepository.class);
    private final AttemptSectionRepository sections = mock(AttemptSectionRepository.class);
    private final AssessmentAttemptRepository attempts = mock(AssessmentAttemptRepository.class);
    private final MockExamProgress mockProgress = mock(MockExamProgress.class);
    private final CreateLearnerSubmissionUseCase useCase = new CreateLearnerSubmissionUseCase(
            submissions, items, sections, attempts, storage,
            new SpeakingRecordingProperties("speaking-recordings", 90, 900), mockProgress);

    @Test
    void rejectsLocalFakeAndAnotherUsersObjectReference() {
        assertThrows(InvalidAssessmentStateException.class,
                () -> useCase.execute(command("local-recording:attempt:item")));
        String otherUserKey = "speaking/" + UUID.randomUUID() + "/" + UUID.randomUUID() + ".webm";
        assertThrows(InvalidAssessmentStateException.class, () -> useCase.execute(command(otherUserKey)));
        verifyNoInteractions(storage);
        verify(submissions, never()).save(any());
    }

    @Test
    void speakingSubmissionWithTextAndNoRecordingIsRejectedAsInvalidState() {
        var command = new CreateLearnerSubmissionCommand(
                userId, null, "{}", Skill.SPEAKING, "transcript", null, "submission-1");

        assertThrows(InvalidAssessmentStateException.class, () -> useCase.execute(command));
        verifyNoInteractions(storage);
        verify(submissions, never()).save(any());
    }

    @Test
    void speakingSubmissionWithBothPayloadsIsRejectedAsInvalidState() {
        var command = new CreateLearnerSubmissionCommand(
                userId, null, "{}", Skill.SPEAKING, "transcript", keyFor(userId), "submission-1");

        assertThrows(InvalidAssessmentStateException.class, () -> useCase.execute(command));
        verifyNoInteractions(storage);
        verify(submissions, never()).save(any());
    }

    @Test
    void rejectsAWellFormedRecordingKeyWhenTheObjectDoesNotExist() {
        String key = keyFor(userId);
        when(storage.exists("speaking-recordings", key)).thenReturn(false);

        assertThrows(InvalidAssessmentStateException.class, () -> useCase.execute(command(key)));
        verify(submissions, never()).save(any());
    }

    @Test
    void acceptsAnExistingRecordingOwnedByTheSubmitter() {
        String key = keyFor(userId);
        when(storage.exists("speaking-recordings", key)).thenReturn(true);
        when(submissions.findByUserIdAndSubmissionKey(userId, "submission-1")).thenReturn(Optional.empty());
        when(submissions.save(any())).thenAnswer(call -> call.getArgument(0));

        var result = useCase.execute(command(key));

        assertEquals(userId, result.userId());
        verify(submissions).save(any(LearnerSubmission.class));
    }

    @Test
    void aMockExamTakesNoEssayOnceItsSkillHasEnded() {
        var item = mockExamItem(AttemptType.MOCK, AttemptStatus.IN_PROGRESS, true);

        assertThrows(InvalidAssessmentStateException.class, () -> useCase.execute(essay(item)));
        verify(submissions, never()).save(any());
    }

    @Test
    void aMockExamTakesNoEssayAfterTheWholeExamEnded() {
        var item = mockExamItem(AttemptType.MOCK, AttemptStatus.IN_PROGRESS, false);
        when(mockProgress.advance(any(), any())).thenReturn(true);

        assertThrows(InvalidAssessmentStateException.class, () -> useCase.execute(essay(item)));
        verify(submissions, never()).save(any());
    }

    @Test
    void aMockExamTakesAnEssayWhileItsSkillIsOpen() {
        var item = mockExamItem(AttemptType.MOCK, AttemptStatus.IN_PROGRESS, false);
        when(submissions.save(any())).thenAnswer(call -> call.getArgument(0));

        var result = useCase.execute(essay(item));

        assertEquals(item, result.attemptItemId());
        verify(submissions).save(any(LearnerSubmission.class));
    }

    @Test
    void anotherKindOfAttemptIsNotHeldToTheMockClock() {
        var item = mockExamItem(AttemptType.PLACEMENT, AttemptStatus.IN_PROGRESS, true);
        when(submissions.save(any())).thenAnswer(call -> call.getArgument(0));

        useCase.execute(essay(item));

        verifyNoInteractions(mockProgress);
        verify(submissions).save(any(LearnerSubmission.class));
    }

    @Test
    void aRepeatOfASubmissionAlreadyTakenIsAnsweredEvenAfterTheSkillEnded() {
        var item = mockExamItem(AttemptType.MOCK, AttemptStatus.IN_PROGRESS, true);
        var taken = new LearnerSubmission(UUID.randomUUID(), userId, item, "{}", Skill.WRITING, "essay", null,
                SubmissionStatus.SUBMITTED, "essay-key", Instant.now());
        when(submissions.findByUserIdAndSubmissionKey(userId, "essay-key")).thenReturn(Optional.of(taken));

        assertEquals(taken.id(), useCase.execute(essay(item)).id());
        verify(submissions, never()).save(any());
    }

    /** An attempt of the given kind with one item; {@code skillEnded} says whether its section is already completed. */
    private UUID mockExamItem(AttemptType type, AttemptStatus status, boolean skillEnded) {
        UUID attemptId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        Instant now = Instant.now();
        var attempt = new AssessmentAttempt(attemptId, userId, UUID.randomUUID(), type, AttemptMode.TIMED,
                AttemptChannel.WEB, status, now, now, null, 0, now, now, null, UUID.randomUUID(),
                AttemptScope.FULL, null, null);
        when(items.findById(itemId)).thenReturn(Optional.of(
                new AttemptItem(itemId, sectionId, UUID.randomUUID(), 1, "{}", null, "[]")));
        var section = new AttemptSection(sectionId, attemptId, UUID.randomUUID(), 1, "{\"skill\":\"WRITING\"}", now,
                skillEnded ? now : null);
        when(sections.findById(sectionId)).thenReturn(Optional.of(section));
        when(attempts.findByIdAndUserId(attemptId, userId)).thenReturn(Optional.of(attempt));
        return itemId;
    }

    private CreateLearnerSubmissionCommand essay(UUID itemId) {
        return new CreateLearnerSubmissionCommand(userId, itemId, "{}", Skill.WRITING, "My essay.", null, "essay-key");
    }

    private CreateLearnerSubmissionCommand command(String reference) {
        return new CreateLearnerSubmissionCommand(userId, null, "{}", Skill.SPEAKING, null, reference, "submission-1");
    }

    private static String keyFor(UUID owner) {
        return "speaking/" + owner + "/" + UUID.randomUUID() + ".webm";
    }
}
