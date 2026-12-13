package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.command.StartAssessmentAttemptCommand;
import com.ieltspath.assessment.application.exception.ContentUnavailableException;
import com.ieltspath.assessment.application.port.ContentPackageProvider;
import com.ieltspath.assessment.application.port.LearnerEntitlement;
import com.ieltspath.assessment.application.exception.PremiumRequiredException;
import com.ieltspath.assessment.application.port.ContentPackageProvider.Item;
import com.ieltspath.assessment.application.port.ContentPackageProvider.KnowledgePointWeight;
import com.ieltspath.assessment.application.port.ContentPackageProvider.Option;
import com.ieltspath.assessment.application.port.ContentPackageProvider.PackageVersion;
import com.ieltspath.assessment.application.port.ContentPackageProvider.QuestionGroup;
import com.ieltspath.assessment.application.port.ContentPackageProvider.Section;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AttemptItem;
import com.ieltspath.assessment.domain.entity.AttemptItemKnowledgePoint;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.PackageNotAttemptableException;
import com.ieltspath.assessment.domain.repository.*;
import com.ieltspath.assessment.domain.vo.AttemptChannel;
import com.ieltspath.assessment.domain.vo.AttemptMode;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.PlacementPool;
import com.ieltspath.assessment.domain.exception.PlacementLimitReachedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StartAssessmentAttemptUseCaseTest {
    @Mock ContentPackageProvider content;
    @Mock LearnerEntitlement entitlement;
    @Mock AssessmentAttemptRepository attempts;
    @Mock AttemptSectionRepository sections;
    @Mock AttemptItemRepository items;
    @Mock AttemptItemKnowledgePointRepository knowledgeSnapshot;

    private final ObjectMapper json = new ObjectMapper();
    private final UUID userId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final UUID questionVersionId = UUID.randomUUID();
    private final UUID knowledgePointId = UUID.randomUUID();

    @Test
    @SuppressWarnings("unchecked")
    void topicTestBecomesTopicGateAndFreezesTheAnswerAwayFromTheQuestion() throws Exception {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("TOPIC_TEST", "Paragraph A.")));

        var started = useCase().execute(command());

        assertEquals(AttemptType.TOPIC_GATE, started.attemptType());
        assertNull(started.expiresAt());
        ArgumentCaptor<AssessmentAttempt> attempt = ArgumentCaptor.forClass(AssessmentAttempt.class);
        verify(attempts).save(attempt.capture());
        assertNull(attempt.getValue().getLearningGoalId());

        ArgumentCaptor<List<AttemptSection>> savedSections = ArgumentCaptor.forClass(List.class);
        verify(sections).saveAll(savedSections.capture());
        JsonNode section = json.readTree(savedSections.getValue().getFirst().snapshot());
        assertEquals("Street trees", section.get("title").asText());
        assertEquals("READING", section.get("skill").asText());
        assertEquals("Paragraph A.", section.get("passage").asText());

        ArgumentCaptor<List<AttemptItem>> savedItems = ArgumentCaptor.forClass(List.class);
        verify(items).saveAll(savedItems.capture());
        AttemptItem item = savedItems.getValue().getFirst();
        JsonNode question = json.readTree(item.questionSnapshot());
        assertEquals("What is the passage mainly about?", question.get("stem").asText());
        assertEquals("B", question.get("options").get(1).get("optionKey").asText());
        assertFalse(item.questionSnapshot().contains("answerSpec"));
        assertFalse(item.questionSnapshot().contains("explanation"));
        JsonNode answer = json.readTree(item.answerSnapshot());
        assertEquals("B", answer.get("answerSpec").get("correct").asText());
        assertEquals(1.0, answer.get("maxScore").asDouble());
        assertEquals(knowledgePointId.toString(),
                json.readTree(item.knowledgeSnapshot()).get(0).get("knowledgePointId").asText());

        ArgumentCaptor<List<AttemptItemKnowledgePoint>> snapshot = ArgumentCaptor.forClass(List.class);
        verify(knowledgeSnapshot).saveAll(snapshot.capture());
        assertEquals(List.of(new AttemptItemKnowledgePoint(item.id(), knowledgePointId, BigDecimal.ONE)),
                snapshot.getValue());
    }

    @Test
    void anUnfinishedTopicTestIsContinuedInsteadOfStartingAnother() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("TOPIC_TEST", "Paragraph A.")));
        var open = AssessmentAttempt.start(userId, versionId, UUID.randomUUID(), AttemptType.TOPIC_GATE,
                AttemptMode.STANDARD, AttemptChannel.WEB, null, com.ieltspath.assessment.domain.vo.AttemptScope.FULL, null, null);
        when(attempts.findNewestFirst(userId, versionId, AttemptType.TOPIC_GATE)).thenReturn(List.of(open));

        var resumed = useCase().execute(command());

        assertEquals(open.getId(), resumed.id());
        verify(attempts, never()).save(any());
        verifyNoInteractions(sections, items);
    }

    @Test
    void anUnfinishedPlacementTestIsContinuedWithoutTakingAnotherStartOfTheLimit() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("PLACEMENT_TEST", null,
                PlacementPool.BAND_0_3)));
        var submitted = placementRun();
        submitted.submit(java.time.Instant.now());
        var open = placementRun();
        when(attempts.findNewestFirst(userId, versionId, AttemptType.PLACEMENT)).thenReturn(List.of(open, submitted));

        var resumed = useCase().execute(command());

        assertEquals(open.getId(), resumed.id());
        verify(attempts, never()).save(any());
        verify(attempts, never()).countPlacementAttemptsSince(any(), any());
        verifyNoInteractions(sections, items);
    }

    @Test
    void aPlacementTestWhoseLastAttemptWasHandedInStartsANewOneWithinTheLimit() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("PLACEMENT_TEST", null,
                PlacementPool.BAND_0_3)));
        var submitted = placementRun();
        submitted.submit(java.time.Instant.now());
        when(attempts.findNewestFirst(userId, versionId, AttemptType.PLACEMENT)).thenReturn(List.of(submitted));

        var started = useCase().execute(command());

        assertNotEquals(submitted.getId(), started.id());
        verify(attempts).save(any());
    }

    @Test
    void anUnfinishedPlacementTestIsContinuedEvenWhenTheLimitIsReached() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("PLACEMENT_TEST", null,
                PlacementPool.BAND_0_3)));
        var open = placementRun();
        when(attempts.findNewestFirst(userId, versionId, AttemptType.PLACEMENT)).thenReturn(List.of(open));

        assertEquals(open.getId(), useCase().execute(command()).id());
        verify(attempts, never()).save(any());
    }

    private AssessmentAttempt placementRun() {
        return AssessmentAttempt.start(userId, versionId, UUID.randomUUID(), AttemptType.PLACEMENT,
                AttemptMode.STANDARD, AttemptChannel.WEB, null, com.ieltspath.assessment.domain.vo.AttemptScope.FULL, null,
                PlacementPool.BAND_0_3);
    }

    @Test
    void openingTheSamePracticeTestAgainContinuesTheUnfinishedRun() {
        PackageVersion practice = version("PRACTICE_TEST", "Paragraph A.");
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(practice));
        var open = practiceRun(AttemptMode.STANDARD, null);
        when(attempts.findNewestFirst(userId, versionId, AttemptType.OFFICIAL_PRACTICE)).thenReturn(List.of(open));
        holdsPartsOf(open, practice.sections().getFirst().sectionId());

        var resumed = useCase().execute(command());

        assertEquals(open.getId(), resumed.id());
        verify(attempts, never()).save(any());
        verifyNoInteractions(items);
    }

    @Test
    void aSubmittedPracticeRunIsNotBroughtBackNorAnOlderUnfinishedOne() {
        PackageVersion practice = version("PRACTICE_TEST", "Paragraph A.");
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(practice));
        var submitted = practiceRun(AttemptMode.STANDARD, null);
        submitted.submit(java.time.Instant.now());
        var abandoned = practiceRun(AttemptMode.STANDARD, null);
        when(attempts.findNewestFirst(userId, versionId, AttemptType.OFFICIAL_PRACTICE))
                .thenReturn(List.of(submitted, abandoned));
        holdsPartsOf(submitted, practice.sections().getFirst().sectionId());

        var started = useCase().execute(command());

        assertNotEquals(submitted.getId(), started.id());
        assertNotEquals(abandoned.getId(), started.id());
        verify(attempts).save(any());
    }

    @Test
    void anUnfinishedRunOfAnotherModeOrOtherPartsIsNotContinued() {
        PackageVersion practice = version("PRACTICE_TEST", "Paragraph A.");
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(practice));
        var timed = practiceRun(AttemptMode.TIMED, java.time.Instant.now().plusSeconds(600));
        var otherParts = practiceRun(AttemptMode.STANDARD, null);
        when(attempts.findNewestFirst(userId, versionId, AttemptType.OFFICIAL_PRACTICE))
                .thenReturn(List.of(timed, otherParts));
        holdsPartsOf(otherParts, UUID.randomUUID());

        var started = useCase().execute(command());

        assertNotEquals(timed.getId(), started.id());
        assertNotEquals(otherParts.getId(), started.id());
        verify(attempts).save(any());
    }

    @Test
    void aTimedRunIsContinuedOnlyWhileItsTimeRuns() {
        PackageVersion practice = timedPracticeVersion();
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(practice));
        var running = practiceRun(AttemptMode.TIMED, java.time.Instant.now().plusSeconds(600));
        var over = practiceRun(AttemptMode.TIMED, java.time.Instant.now().minusSeconds(1));
        when(attempts.findNewestFirst(userId, versionId, AttemptType.OFFICIAL_PRACTICE))
                .thenReturn(List.of(running), List.of(over));
        holdsPartsOf(running, practice.sections().getFirst().sectionId());
        holdsPartsOf(over, practice.sections().getFirst().sectionId());
        var timedCommand = new StartAssessmentAttemptCommand(userId, versionId, AttemptMode.TIMED, AttemptChannel.WEB);

        assertEquals(running.getId(), useCase().execute(timedCommand).id());
        assertNotEquals(over.getId(), useCase().execute(timedCommand).id());
    }

    private AssessmentAttempt practiceRun(AttemptMode mode, java.time.Instant expiresAt) {
        return AssessmentAttempt.start(userId, versionId, UUID.randomUUID(), AttemptType.OFFICIAL_PRACTICE, mode,
                AttemptChannel.WEB, expiresAt, com.ieltspath.assessment.domain.vo.AttemptScope.FULL, null);
    }

    private void holdsPartsOf(AssessmentAttempt attempt, UUID contentSectionId) {
        when(sections.findByAttemptId(attempt.getId())).thenReturn(List.of(new AttemptSection(UUID.randomUUID(),
                attempt.getId(), contentSectionId, 1, "{}")));
    }

    private PackageVersion timedPracticeVersion() {
        Section plain = version("PRACTICE_TEST", "Paragraph A.").sections().getFirst();
        return new PackageVersion(versionId, UUID.randomUUID(), "PRACTICE_TEST", List.of(new Section(plain.sectionId(),
                plain.title(), plain.skill(), plain.instructions(), plain.sortOrder(), plain.passage(), plain.audio(),
                plain.items(), null, 1200, List.of())), null);
    }

    @Test
    void placementPoolIsCapturedOnTheAttemptAtStart() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("PLACEMENT_TEST", null,
                PlacementPool.BAND_0_3)));
        useCase().execute(command());
        ArgumentCaptor<AssessmentAttempt> attempt = ArgumentCaptor.forClass(AssessmentAttempt.class);
        verify(attempts).save(attempt.capture());
        assertEquals(PlacementPool.BAND_0_3, attempt.getValue().getPlacementPool());
    }

    @Test
    void officialPracticeAttemptDoesNotCaptureAnUnrelatedPlacementPool() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("PRACTICE_TEST", null,
                PlacementPool.BAND_0_3)));
        useCase().execute(command());
        ArgumentCaptor<AssessmentAttempt> attempt = ArgumentCaptor.forClass(AssessmentAttempt.class);
        verify(attempts).save(attempt.capture());
        assertEquals(AttemptType.OFFICIAL_PRACTICE, attempt.getValue().getAttemptType());
        assertNull(attempt.getValue().getPlacementPool());
    }

    @Test
    void taggedListeningPracticeCannotStartForALearnerWithoutPremium() {
        UUID listeningPracticeVersionId = UUID.fromString("2d000000-0000-4000-8000-060000001005");
        UUID listeningPracticePackageId = UUID.fromString("2d000000-0000-4000-8000-050000001005");
        PackageVersion base = version("PRACTICE_TEST", null);
        when(content.findPackageVersion(listeningPracticeVersionId)).thenReturn(Optional.of(new PackageVersion(
                listeningPracticeVersionId, listeningPracticePackageId, base.packageType(), base.sections(),
                base.placementPool(), "PREMIUM_CONTENT")));
        when(entitlement.premium()).thenReturn(false);

        assertThrows(PremiumRequiredException.class,
                () -> useCase().execute(command(listeningPracticeVersionId)));
        verify(entitlement).premium();
        verify(content).findPackageVersion(listeningPracticeVersionId);
        verifyNoInteractions(attempts, sections, items, knowledgeSnapshot);
    }

    @Test
    void assessmentRefusesTheFourthPlacementStartInItsRollingWindow() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("PLACEMENT_TEST", null,
                PlacementPool.BAND_0_3)));
        when(attempts.countPlacementAttemptsSince(eq(userId), any())).thenReturn(3L);
        assertThrows(PlacementLimitReachedException.class, () -> useCase().execute(command()));
        verify(attempts, never()).save(any());
    }

    @Test
    void premiumPracticeStartsOnlyAfterAccessConfirmsTheSubscription() {
        PackageVersion base = version("PRACTICE_TEST", null);
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(new PackageVersion(
                versionId, base.packageId(), base.packageType(), base.sections(), base.placementPool(), "PREMIUM_CONTENT")));
        when(entitlement.premium()).thenReturn(true);

        assertEquals(AttemptType.OFFICIAL_PRACTICE, useCase().execute(command()).attemptType());

        var order = inOrder(content, entitlement, attempts);
        order.verify(content).findPackageVersion(versionId);
        order.verify(entitlement).premium();
        order.verify(attempts).save(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"TOPIC_TEST", "COURSE_TEST", "PLACEMENT_TEST"})
    void anyPremiumTaggedPackageRequiresAccessBeforeCreatingAnAttempt(String packageType) {
        PackageVersion base = version(packageType, null, "PLACEMENT_TEST".equals(packageType) ? PlacementPool.BAND_0_3 : null);
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(new PackageVersion(
                versionId, base.packageId(), base.packageType(), base.sections(), base.placementPool(), "PREMIUM_CONTENT")));

        assertThrows(PremiumRequiredException.class, () -> useCase().execute(command()));
        verify(entitlement).premium();
        verifyNoInteractions(attempts, sections, items, knowledgeSnapshot);
    }

    @Test
    void unavailableEntitlementCreatesNoPremiumAttemptOrSnapshot() {
        PackageVersion base = version("PRACTICE_TEST", null);
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(new PackageVersion(
                versionId, base.packageId(), base.packageType(), base.sections(), base.placementPool(), "PREMIUM_CONTENT")));
        when(entitlement.premium()).thenThrow(new com.ieltspath.assessment.application.exception.EntitlementUnavailableException(null));

        assertThrows(com.ieltspath.assessment.application.exception.EntitlementUnavailableException.class,
                () -> useCase().execute(command()));
        verifyNoInteractions(attempts, sections, items, knowledgeSnapshot);
    }

    @Test
    void freePracticeNeedsNoSubscriptionLookup() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("PRACTICE_TEST", null)));

        assertEquals(AttemptType.OFFICIAL_PRACTICE, useCase().execute(command()).attemptType());

        verifyNoInteractions(entitlement);
    }

    @Test
    void sectionWithoutPassageOmitsTheKey() throws Exception {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("TOPIC_TEST", null)));

        useCase().execute(command());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AttemptSection>> savedSections = ArgumentCaptor.forClass(List.class);
        verify(sections).saveAll(savedSections.capture());
        assertFalse(json.readTree(savedSections.getValue().getFirst().snapshot()).has("passage"));
    }

    @Test
    void practiceSetsAndLessonsCannotBeTakenAsAttempts() {
        for (String type : List.of("PRACTICE_SET", "LESSON")) {
            when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version(type, null)));
            assertThrows(PackageNotAttemptableException.class, () -> useCase().execute(command()));
        }
        verifyNoInteractions(attempts, sections, items, knowledgeSnapshot);
    }

    @Test
    void contentFailureOrUnknownVersionWritesNothing() {
        when(content.findPackageVersion(versionId)).thenThrow(new ContentUnavailableException("down"));
        assertThrows(ContentUnavailableException.class, () -> useCase().execute(command()));

        reset(content);
        when(content.findPackageVersion(versionId)).thenReturn(Optional.empty());
        assertThrows(AssessmentNotFoundException.class, () -> useCase().execute(command()));

        verifyNoInteractions(attempts, sections, items, knowledgeSnapshot);
    }

    @Test
    void aMockTestCannotBeStartedThroughTheLearnersOwnRequest() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("MOCK_TEST", null)));

        var refused = assertThrows(PackageNotAttemptableException.class, () -> useCase().execute(command()));

        assertTrue(refused.getMessage().contains("Thi thử"));
        verify(sections, never()).saveAll(any());
    }

    @Test
    void timedModeNeverAddsADeadlineToPackagesThatAreNotPracticeTests() {
        for (String type : List.of("PLACEMENT_TEST", "TOPIC_TEST", "COURSE_TEST")) {
            when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version(type, "Paragraph A.")));

            var started = useCase().execute(new StartAssessmentAttemptCommand(userId, versionId, AttemptMode.TIMED,
                    AttemptChannel.WEB));

            assertNull(started.expiresAt(), type);
        }
    }

    @Test
    void timedPracticeTestNeedsATimeLimitOnEverySection() {
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(version("PRACTICE_TEST", "Paragraph A.")));

        assertThrows(PackageNotAttemptableException.class, () -> useCase().execute(new StartAssessmentAttemptCommand(
                userId, versionId, AttemptMode.TIMED, AttemptChannel.WEB)));
    }

    @Test
    void aQuestionGroupWithoutAnIdOrFormatCodeIsNotAttemptable() {
        for (QuestionGroup group : List.of(new QuestionGroup(null, 1, "MATCHING", "x"),
                new QuestionGroup(UUID.randomUUID(), 1, null, "x"))) {
            when(content.findPackageVersion(versionId)).thenReturn(Optional.of(versionWithGroup(group)));

            assertThrows(PackageNotAttemptableException.class, () -> useCase().execute(command()));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void questionGroupsAreFrozenInTheSectionSnapshotAndMissingInstructionsBecomeEmpty() throws Exception {
        UUID groupId = UUID.randomUUID();
        when(content.findPackageVersion(versionId)).thenReturn(Optional.of(
                versionWithGroup(new QuestionGroup(groupId, 2, "MATCHING", null))));

        useCase().execute(command());

        ArgumentCaptor<List<AttemptSection>> savedSections = ArgumentCaptor.forClass(List.class);
        verify(sections).saveAll(savedSections.capture());
        JsonNode group = json.readTree(savedSections.getValue().getFirst().snapshot()).get("groups").get(0);
        assertEquals(groupId.toString(), group.get("groupId").asText());
        assertEquals(2, group.get("sortOrder").asInt());
        assertEquals("MATCHING", group.get("formatCode").asText());
        assertEquals("", group.get("instructions").asText());
    }

    private PackageVersion versionWithGroup(QuestionGroup group) {
        Section plain = version("TOPIC_TEST", "Paragraph A.").sections().getFirst();
        return new PackageVersion(versionId, "TOPIC_TEST", List.of(new Section(plain.sectionId(), plain.title(),
                plain.skill(), plain.instructions(), plain.sortOrder(), plain.passage(), plain.audio(), plain.items(),
                null, null, List.of(group))));
    }

    private StartAssessmentAttemptCommand command() {
        return command(versionId);
    }

    private StartAssessmentAttemptCommand command(UUID packageVersionId) {
        return new StartAssessmentAttemptCommand(userId, packageVersionId, AttemptMode.STANDARD, AttemptChannel.WEB);
    }

    private PackageVersion version(String type, String passage) {
        return version(type, passage, null);
    }

    private PackageVersion version(String type, String passage, PlacementPool pool) {
        Item item = new Item(questionVersionId, 1, "What is the passage mainly about?",
                List.of(new Option("A", "How oak trees grow in cities", 1),
                        new Option("B", "The ways street trees improve city life", 2)),
                Map.of("type", "CHOICE", "correct", "B"), "All three paragraphs describe benefits.", BigDecimal.ONE,
                List.of(new KnowledgePointWeight(knowledgePointId, BigDecimal.ONE)));
        return new PackageVersion(versionId, UUID.randomUUID(), type, List.of(new Section(UUID.randomUUID(), "Street trees", "READING",
                null, 1, passage, null, List.of(item))), pool);
    }

    private StartAssessmentAttemptUseCase useCase() {
        return new StartAssessmentAttemptUseCase(content,
                new AttemptCreator(attempts, sections, items, knowledgeSnapshot, json,
                        org.mockito.Mockito.mock(com.ieltspath.assessment.application.port.PlacementAttemptLock.class), 3,
                        org.mockito.Mockito.mock(com.ieltspath.assessment.application.port.TestExaminerReviewStore.class)),
                entitlement, attempts, sections);
    }
}
