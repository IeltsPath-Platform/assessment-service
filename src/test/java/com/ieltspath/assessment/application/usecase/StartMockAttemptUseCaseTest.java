package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.exception.PremiumRequiredException;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.ContentPackageProvider.Section;
import com.ieltspath.assessment.application.port.LearnerEntitlement;
import com.ieltspath.assessment.application.result.AssessmentAttemptResult;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.PackageNotAttemptableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StartMockAttemptUseCaseTest {
    private final UUID userId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();
    private ContentPackageProvider content;
    private LearnerEntitlement entitlement;
    private MockAttemptCreator creator;
    private StartMockAttemptUseCase useCase;

    @BeforeEach
    void setUp() {
        content = mock(ContentPackageProvider.class);
        entitlement = mock(LearnerEntitlement.class);
        creator = mock(MockAttemptCreator.class);
        useCase = new StartMockAttemptUseCase(content, entitlement, creator);
    }

    @Test
    void startsAFullExamForAFreeLearnerAndPassesThePremiumFlag() {
        offer("MOCK_TEST", null, fullExam());
        var started = new MockAttemptCreator.Started(mock(AssessmentAttemptResult.class), MockAttemptCreator.Outcome.CREATED);
        when(creator.create(any(), any(), any(), any(), anyBoolean())).thenReturn(started);

        assertThat(useCase.execute(userId, requestId, versionId)).isSameAs(started);

        verify(creator).create(any(), any(), any(), any(), org.mockito.ArgumentMatchers.eq(false));
    }

    @Test
    void sectionsAreHandedOverInExamOrderWhateverOrderContentSentThem() {
        List<Section> shuffled = fullExam().reversed();
        offer("MOCK_TEST", null, shuffled);
        when(entitlement.premium()).thenReturn(true);

        useCase.execute(userId, requestId, versionId);

        var sections = org.mockito.ArgumentCaptor.<List<Section>>captor();
        verify(creator).create(any(), any(), any(), sections.capture(), org.mockito.ArgumentMatchers.eq(true));
        assertThat(sections.getValue()).extracting(Section::skill)
                .containsExactly("LISTENING", "LISTENING", "READING", "WRITING", "SPEAKING");
    }

    @Test
    void aPremiumTaggedTestIsRefusedToAFreeLearner() {
        offer("MOCK_TEST", "PREMIUM_PRACTICE", fullExam());

        assertThatThrownBy(() -> useCase.execute(userId, requestId, versionId)).isInstanceOf(PremiumRequiredException.class);
        verify(creator, never()).create(any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void aPremiumTaggedTestStartsForAPremiumLearner() {
        offer("MOCK_TEST", "PREMIUM_PRACTICE", fullExam());
        when(entitlement.premium()).thenReturn(true);

        useCase.execute(userId, requestId, versionId);

        verify(creator).create(any(), any(), any(), any(), org.mockito.ArgumentMatchers.eq(true));
    }

    @Test
    void onlyAMockTestCanBeStartedHere() {
        offer("PRACTICE_TEST", null, fullExam());

        assertThatThrownBy(() -> useCase.execute(userId, requestId, versionId)).isInstanceOf(PackageNotAttemptableException.class);
    }

    @Test
    void anUnknownVersionIsNotFound() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(userId, requestId, versionId)).isInstanceOf(AssessmentNotFoundException.class);
    }

    @Test
    void aTestMissingASkillOrAClockOrTheExamOrderIsRefused() {
        offer("MOCK_TEST", null, List.of(section("LISTENING", 1, 1800), section("READING", 2, 3600),
                section("WRITING", 3, 3600)));
        assertThatThrownBy(() -> useCase.execute(userId, requestId, versionId)).isInstanceOf(PackageNotAttemptableException.class)
                .hasMessageContaining("bốn kỹ năng");

        offer("MOCK_TEST", null, List.of(section("LISTENING", 1, null), section("READING", 2, 3600),
                section("WRITING", 3, 3600), section("SPEAKING", 4, 840)));
        assertThatThrownBy(() -> useCase.execute(userId, requestId, versionId)).isInstanceOf(PackageNotAttemptableException.class)
                .hasMessageContaining("thời gian");

        offer("MOCK_TEST", null, List.of(section("LISTENING", 1, 1800), section("READING", 2, 3600),
                section("LISTENING", 3, null), section("WRITING", 4, 3600), section("SPEAKING", 5, 840)));
        assertThatThrownBy(() -> useCase.execute(userId, requestId, versionId)).isInstanceOf(PackageNotAttemptableException.class)
                .hasMessageContaining("thứ tự");
        verify(creator, never()).create(any(), any(), any(), any(), anyBoolean());
    }

    private void offer(String type, String requiredFeature, List<Section> sections) {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(new ContentPackageProvider.PackageVersion(
                versionId, UUID.randomUUID(), type, sections, null, requiredFeature)));
    }

    private List<Section> fullExam() {
        return List.of(section("LISTENING", 1, 1800), section("LISTENING", 2, null), section("READING", 3, 3600),
                section("WRITING", 4, 3600), section("SPEAKING", 5, 840));
    }

    private Section section(String skill, int order, Integer clock) {
        return new Section(UUID.randomUUID(), skill + order, skill, null, order, null, null, List.of(), null, clock,
                List.of());
    }
}
