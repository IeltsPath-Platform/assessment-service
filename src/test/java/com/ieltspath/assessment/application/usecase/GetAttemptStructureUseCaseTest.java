package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.exception.ContentUnavailableException;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import org.springframework.transaction.PlatformTransactionManager;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.AttemptNotRebuildableException;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AttemptItemRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GetAttemptStructureUseCaseTest {
    @Mock AssessmentAttemptRepository attempts;
    @Mock AttemptSectionRepository sections;
    @Mock AttemptItemRepository items;

    private final UUID userId = UUID.randomUUID();
    private final UUID attemptId = UUID.randomUUID();
    private final ContentPackageProvider content = mock(ContentPackageProvider.class);

    private GetAttemptStructureUseCase useCase() {
        return new GetAttemptStructureUseCase(attempts, sections, items, new ObjectMapper(),
                mock(MockExamProgress.class), content, mock(PlatformTransactionManager.class));
    }

    @Test
    void premiumAudioGetsAFreshAddressAtEveryRead() {
        UUID contentSectionId = listeningAttempt();
        when(content.findPackageVersion(any())).thenReturn(Optional.of(versionWithAudio(contentSectionId,
                "https://storage.test/sign/a.mp3?token=1", "https://storage.test/public/a.mp3")));

        var result = useCase().execute(userId, attemptId);

        assertTrue(result.sections().getFirst().snapshot().contains("sign/a.mp3?token=1"));
    }

    @Test
    void freeAudioKeepsTheStoredAddress() {
        UUID contentSectionId = listeningAttempt();
        when(content.findPackageVersion(any())).thenReturn(Optional.of(versionWithAudio(contentSectionId,
                "https://storage.test/public/b.mp3", "https://storage.test/public/b.mp3")));

        var result = useCase().execute(userId, attemptId);

        assertTrue(result.sections().getFirst().snapshot().contains("public/a.mp3"));
    }

    @Test
    void theAttemptStillOpensWhenContentCannotSign() {
        listeningAttempt();
        when(content.findPackageVersion(any())).thenThrow(new ContentUnavailableException("Content is down"));

        var result = useCase().execute(userId, attemptId);

        assertTrue(result.sections().getFirst().snapshot().contains("public/a.mp3"));
    }

    private UUID listeningAttempt() {
        UUID contentSectionId = UUID.randomUUID();
        var attempt = mock(AssessmentAttempt.class);
        when(attempt.getPackageVersionId()).thenReturn(UUID.randomUUID());
        when(attempts.findByIdAndUserId(attemptId, userId)).thenReturn(Optional.of(attempt));
        when(sections.findByAttemptId(attemptId)).thenReturn(List.of(new AttemptSection(UUID.randomUUID(), attemptId,
                contentSectionId, 1, "{\"audio\":{\"url\":\"https://storage.test/public/a.mp3\"}}")));
        when(items.findByAttemptId(attemptId)).thenReturn(List.of());
        return contentSectionId;
    }

    private static ContentPackageProvider.PackageVersion versionWithAudio(UUID sectionId, String url, String stable) {
        var audio = new ContentPackageProvider.Audio(UUID.randomUUID(), url, 60, null, stable);
        return new ContentPackageProvider.PackageVersion(UUID.randomUUID(), "PRACTICE_TEST", List.of(
                new ContentPackageProvider.Section(sectionId, "Part 1", "LISTENING", null, 1, null, audio, List.of())));
    }

    @Test
    void ownerGetsQuestionAndKnowledgeSnapshotsWithoutAnswer() throws Exception {
        UUID sectionId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        UUID questionVersionId = UUID.randomUUID();
        when(attempts.findByIdAndUserId(attemptId, userId))
                .thenReturn(Optional.of(mock(AssessmentAttempt.class)));
        when(sections.findByAttemptId(attemptId)).thenReturn(List.of(
                new AttemptSection(sectionId, attemptId, UUID.randomUUID(), 1, "{\"title\":\"Reading\"}")));
        when(items.findByAttemptId(attemptId)).thenReturn(List.of(
                new AttemptItem(itemId, sectionId, questionVersionId, 1,
                        "{\"stem\":\"Question\"}", "{\"correct\":\"A\"}", "{\"kp\":\"KP1\"}")));

        var result = useCase().execute(userId, attemptId);
        var item = result.sections().getFirst().items().getFirst();
        assertEquals(itemId, item.id());
        assertEquals(questionVersionId, item.questionVersionId());
        assertEquals("{\"stem\":\"Question\"}", item.questionSnapshot());
        assertEquals("{\"kp\":\"KP1\"}", item.knowledgeSnapshot());
        assertFalse(new ObjectMapper().writeValueAsString(result.sections()).contains("answerSnapshot"));
    }

    @Test
    void givesOnlyTheLengthOfASpokenAnswer() throws Exception {
        UUID sectionId = UUID.randomUUID();
        when(attempts.findByIdAndUserId(attemptId, userId))
                .thenReturn(Optional.of(mock(AssessmentAttempt.class)));
        when(sections.findByAttemptId(attemptId))
                .thenReturn(List.of(new AttemptSection(sectionId, attemptId, UUID.randomUUID(), 1, "{}")));
        when(items.findByAttemptId(attemptId)).thenReturn(List.of(
                answered(sectionId, 1,
                        "{\"answerSpec\":{\"type\":\"SPEAKING\",\"durationSeconds\":120,\"secret\":\"x\"}}"),
                answered(sectionId, 2, "{\"answerSpec\":{\"type\":\"FILL\",\"durationSeconds\":30}}"),
                answered(sectionId, 3, "{\"answerSpec\":{\"type\":\"SPEAKING\"}}"),
                answered(sectionId, 4, null)));

        var result = useCase().execute(userId, attemptId);

        assertEquals(java.util.Arrays.asList(120, null, null, null), result.sections().getFirst().items().stream()
                .map(value -> value.answerSeconds()).toList());
        assertFalse(new ObjectMapper().findAndRegisterModules().writeValueAsString(result).contains("secret"));
    }

    private static AttemptItem answered(UUID sectionId, int sortOrder, String answerSnapshot) {
        return new AttemptItem(UUID.randomUUID(), sectionId, UUID.randomUUID(), sortOrder, "{}", answerSnapshot, "[]");
    }

    @Test
    void aSubmittedPracticeRunMissingAQuestionIsNotShownAsIfItWereWhole() {
        UUID contentSectionId = submittedPracticeWithOneItem();
        when(content.findPackageVersion(any())).thenReturn(Optional.of(versionWithItems(contentSectionId, 2)));

        assertThrows(AttemptNotRebuildableException.class, () -> useCase().execute(userId, attemptId));
    }

    @Test
    void aSubmittedPracticeRunWithEveryQuestionOpens() {
        UUID contentSectionId = submittedPracticeWithOneItem();
        when(content.findPackageVersion(any())).thenReturn(Optional.of(versionWithItems(contentSectionId, 1)));

        var result = useCase().execute(userId, attemptId);

        assertEquals(1, result.sections().getFirst().items().size());
    }

    private UUID submittedPracticeWithOneItem() {
        UUID sectionId = UUID.randomUUID();
        UUID contentSectionId = UUID.randomUUID();
        var attempt = mock(AssessmentAttempt.class);
        when(attempt.getPackageVersionId()).thenReturn(UUID.randomUUID());
        when(attempt.getAttemptType()).thenReturn(AttemptType.OFFICIAL_PRACTICE);
        when(attempt.getStatus()).thenReturn(AttemptStatus.SUBMITTED);
        when(attempts.findByIdAndUserId(attemptId, userId)).thenReturn(Optional.of(attempt));
        when(sections.findByAttemptId(attemptId))
                .thenReturn(List.of(new AttemptSection(sectionId, attemptId, contentSectionId, 1, "{}")));
        when(items.findByAttemptId(attemptId)).thenReturn(List.of(answered(sectionId, 1, "{}")));
        return contentSectionId;
    }

    private static ContentPackageProvider.PackageVersion versionWithItems(UUID sectionId, int count) {
        List<ContentPackageProvider.Item> published = java.util.stream.IntStream.range(0, count)
                .mapToObj(index -> mock(ContentPackageProvider.Item.class)).toList();
        return new ContentPackageProvider.PackageVersion(UUID.randomUUID(), "PRACTICE_TEST", List.of(
                new ContentPackageProvider.Section(sectionId, "Part 1", "READING", null, 1, null, null, published)));
    }

    @Test
    void anotherUsersAttemptIsNotVisible() {
        when(attempts.findByIdAndUserId(attemptId, userId)).thenReturn(Optional.empty());

        assertThrows(AssessmentNotFoundException.class,
                () -> useCase().execute(userId, attemptId));
        verifyNoInteractions(sections, items);
    }
}
