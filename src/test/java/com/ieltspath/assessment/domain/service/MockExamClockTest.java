package com.ieltspath.assessment.domain.service;

import com.ieltspath.assessment.domain.service.MockExamClock.Part;
import com.ieltspath.assessment.domain.vo.Skill;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class MockExamClockTest {
    private static final Instant T0 = Instant.parse("2026-12-07T08:00:00Z");

    @Test
    void sectionsOfOneSkillShareTheClockOfTheFirstOne() {
        var windows = MockExamClock.windows(List.of(
                part(Skill.LISTENING, 1800, T0, null), part(Skill.LISTENING, null, T0, null),
                part(Skill.READING, 3600, null, null)));

        assertThat(windows).hasSize(2);
        assertThat(windows.getFirst().parts()).hasSize(2);
        assertThat(windows.getFirst().deadline()).isEqualTo(T0.plusSeconds(1800));
        assertThat(windows.getFirst().completed()).isFalse();
    }

    @Test
    void aWindowThatHasNotOpenedHasNoDeadline() {
        var windows = MockExamClock.windows(List.of(part(Skill.READING, 3600, null, null)));

        assertThat(windows.getFirst().started()).isFalse();
        assertThat(windows.getFirst().deadline()).isNull();
    }

    @Test
    void windowsFollowExamOrderEvenWhenPartsAreListedOutOfOrder() {
        var windows = MockExamClock.windows(List.of(part(Skill.SPEAKING, 840, null, null),
                part(Skill.LISTENING, 1800, T0, null)));

        assertThat(windows).extracting(MockExamClock.Window::skill).containsExactly(Skill.LISTENING, Skill.SPEAKING);
    }

    @Test
    void theCurrentWindowIsTheFirstOneNotFinishedAndNoneRemainsAtTheEnd() {
        Instant end = T0.plusSeconds(1800);
        var windows = MockExamClock.windows(List.of(part(Skill.LISTENING, 1800, T0, end),
                part(Skill.READING, 3600, end, null)));

        assertThat(MockExamClock.current(windows)).get().extracting(MockExamClock.Window::skill).isEqualTo(Skill.READING);

        var finished = MockExamClock.windows(List.of(part(Skill.LISTENING, 1800, T0, end)));
        assertThat(MockExamClock.current(finished)).isEmpty();
    }

    @Test
    void aWindowIsFinishedOnlyWhenEveryPartIs() {
        Instant end = T0.plusSeconds(60);
        var windows = MockExamClock.windows(List.of(part(Skill.LISTENING, 1800, T0, end), part(Skill.LISTENING, null, T0, null)));

        assertThat(windows.getFirst().completed()).isFalse();
    }

    private static Part part(Skill skill, Integer limit, Instant startedAt, Instant completedAt) {
        return new Part(UUID.randomUUID(), skill, limit, startedAt, completedAt);
    }
}
