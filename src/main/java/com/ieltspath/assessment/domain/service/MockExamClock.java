package com.ieltspath.assessment.domain.service;

import com.ieltspath.assessment.domain.vo.Skill;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The clock of a mock exam. The four skills run in exam order and each skill is one window with one clock: the time
 * limit of its first section, counted from the moment the window opens. Later sections of the same skill share that
 * window. A window opens when the one before it ends, so every deadline follows from the server's own timestamps.
 */
public final class MockExamClock {
    public static final List<Skill> ORDER = List.of(Skill.LISTENING, Skill.READING, Skill.WRITING, Skill.SPEAKING);

    private MockExamClock() {}

    /** One section of the attempt as the clock sees it. */
    public record Part(UUID sectionId, Skill skill, Integer timeLimitSeconds, Instant startedAt, Instant completedAt) {}

    /** The sections of one skill. {@code deadline} is null until the window has opened. */
    public record Window(Skill skill, List<Part> parts, Integer limitSeconds, Instant startedAt, Instant deadline,
                         boolean completed) {
        public boolean started() {
            return startedAt != null;
        }
    }

    /** Windows in exam order; a skill with no section has no window. {@code parts} must follow the attempt's section order. */
    public static List<Window> windows(List<Part> parts) {
        List<Window> windows = new ArrayList<>();
        for (Skill skill : ORDER) {
            List<Part> ofSkill = parts.stream().filter(part -> part.skill() == skill).toList();
            if (ofSkill.isEmpty()) continue;
            Part first = ofSkill.getFirst();
            Instant startedAt = first.startedAt();
            Instant deadline = startedAt != null && first.timeLimitSeconds() != null
                    ? startedAt.plusSeconds(first.timeLimitSeconds()) : null;
            boolean completed = ofSkill.stream().allMatch(part -> part.completedAt() != null);
            windows.add(new Window(skill, ofSkill, first.timeLimitSeconds(), startedAt, deadline, completed));
        }
        return List.copyOf(windows);
    }

    /** The window the learner is in: the first one not finished. Empty once every window has ended. */
    public static Optional<Window> current(List<Window> windows) {
        return windows.stream().filter(window -> !window.completed()).findFirst();
    }
}
