package com.ieltspath.assessment.application.usecase;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
import com.ieltspath.assessment.domain.entity.AttemptSection;
import com.ieltspath.assessment.domain.repository.AssessmentAttemptRepository;
import com.ieltspath.assessment.domain.repository.AttemptSectionRepository;
import com.ieltspath.assessment.domain.service.MockExamClock;
import com.ieltspath.assessment.domain.service.MockExamClock.Part;
import com.ieltspath.assessment.domain.service.MockExamClock.Window;
import com.ieltspath.assessment.domain.vo.AttemptStatus;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.vo.Skill;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Moves a mock exam along its clock. A skill that runs out of time is locked at its deadline, the next skill opens at
 * that same instant, and once the last skill has ended the attempt is submitted and handed to grading. Everything is
 * derived from the timestamps already stored, so reading, saving, the learner's own button and the background job all
 * reach the same state whoever gets there first.
 */
@Service
public class MockExamProgress {
    private final AssessmentAttemptRepository attempts;
    private final AttemptSectionRepository sections;
    private final MockExamGradingService grading;
    private final MockExamAiGrading aiGrading;
    private final ObjectMapper json;
    private final long graceSeconds;

    public MockExamProgress(AssessmentAttemptRepository attempts, AttemptSectionRepository sections,
                            MockExamGradingService grading, MockExamAiGrading aiGrading, ObjectMapper json,
                            @Value("${assessment.mock.grace-seconds:10}") long graceSeconds) {
        this.attempts = attempts;
        this.sections = sections;
        this.grading = grading;
        this.aiGrading = aiGrading;
        this.json = json;
        this.graceSeconds = graceSeconds;
    }

    /** Opens the first skill at the start of the attempt. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void begin(AssessmentAttempt attempt) {
        settle(attempt, attempt.getStartedAt(), Mode.RUNNING);
    }

    /** Locks every skill whose time has run out. Returns true when the attempt ended. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean advance(AssessmentAttempt attempt, Instant now) {
        if (!running(attempt)) return false;
        return settle(attempt, now, Mode.RUNNING);
    }

    /** The learner hands in the skill they are in; the next one opens at once. Returns true when the attempt ended. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean finishCurrentSkill(AssessmentAttempt attempt, Instant now) {
        if (!running(attempt)) return false;
        return settle(attempt, now, Mode.FINISH_CURRENT);
    }

    /** The learner hands in the whole exam; skills not reached stay empty. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean finishAll(AssessmentAttempt attempt, Instant now) {
        if (!running(attempt)) return false;
        return settle(attempt, now, Mode.FINISH_ALL);
    }

    /** The deadline of each section whose skill has opened, keyed by attempt section id. */
    public Map<UUID, Instant> deadlines(List<AttemptSection> attemptSections) {
        Map<UUID, Instant> byId = new HashMap<>();
        for (Window window : MockExamClock.windows(parts(attemptSections))) {
            if (window.deadline() == null) continue;
            window.parts().forEach(part -> byId.put(part.sectionId(), window.deadline()));
        }
        return byId;
    }

    private static boolean running(AssessmentAttempt attempt) {
        return attempt.getAttemptType() == AttemptType.MOCK && attempt.getStatus() == AttemptStatus.IN_PROGRESS;
    }

    private enum Mode { RUNNING, FINISH_CURRENT, FINISH_ALL }

    private boolean settle(AssessmentAttempt attempt, Instant now, Mode mode) {
        List<AttemptSection> all = sections.findByAttemptId(attempt.getId());
        Map<UUID, AttemptSection> byId = new HashMap<>();
        all.forEach(section -> byId.put(section.id(), section));
        Instant opensAt = attempt.getStartedAt();
        Instant lastEnd = opensAt;
        // True while the next unfinished window is to be ended now by the learner rather than by its clock.
        boolean endNext = mode != Mode.RUNNING;
        boolean ended = true;
        Map<UUID, AttemptSection> changed = new HashMap<>();

        for (Window window : MockExamClock.windows(parts(all))) {
            if (window.completed()) {
                lastEnd = latest(window);
                opensAt = lastEnd;
                continue;
            }
            Instant startedAt = window.startedAt() != null ? window.startedAt() : opensAt;
            Instant deadline = window.limitSeconds() == null ? null : startedAt.plusSeconds(window.limitSeconds());
            Instant endsAt;
            if (endNext) {
                endsAt = now;
                if (mode == Mode.FINISH_CURRENT) endNext = false;
            } else if (deadline != null && !now.isBefore(deadline.plusSeconds(graceSeconds))) {
                endsAt = deadline;
            } else {
                open(window, startedAt, byId, changed);
                ended = false;
                break;
            }
            for (Part part : window.parts()) {
                AttemptSection section = changed.getOrDefault(part.sectionId(), byId.get(part.sectionId()));
                changed.put(section.id(), section.start(startedAt).complete(endsAt));
            }
            opensAt = endsAt;
            lastEnd = endsAt;
        }
        if (!changed.isEmpty()) sections.saveAll(new ArrayList<>(changed.values()));
        if (!ended) return false;

        attempt.submit(lastEnd);
        var saved = attempts.save(attempt);
        grading.gradeListeningAndReading(saved);
        aiGrading.onSubmit(saved);
        return true;
    }
    /** Starts the parts of a window that has just opened. */
    private static void open(Window window, Instant startedAt, Map<UUID, AttemptSection> byId,
                             Map<UUID, AttemptSection> changed) {
        for (Part part : window.parts()) {
            AttemptSection section = changed.getOrDefault(part.sectionId(), byId.get(part.sectionId()));
            if (section.startedAt() == null) changed.put(section.id(), section.start(startedAt));
        }
    }

    private static Instant latest(Window window) {
        return window.parts().stream().map(Part::completedAt).max(Instant::compareTo).orElseThrow();
    }

    private List<Part> parts(List<AttemptSection> attemptSections) {
        List<Part> parts = new ArrayList<>(attemptSections.size());
        for (AttemptSection section : attemptSections) {
            try {
                JsonNode snapshot = json.readTree(section.snapshot());
                Skill skill = Skill.valueOf(snapshot.path("skill").asText());
                JsonNode limit = snapshot.path("timeLimitSeconds");
                parts.add(new Part(section.id(), skill, limit.isIntegralNumber() ? limit.intValue() : null,
                        section.startedAt(), section.completedAt()));
            } catch (JsonProcessingException | IllegalArgumentException invalid) {
                throw new IllegalStateException("Mock exam section " + section.id() + " has no usable skill", invalid);
            }
        }
        return parts;
    }
}
