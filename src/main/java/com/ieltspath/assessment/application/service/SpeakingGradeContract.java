package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore.RecordingItem;
import com.ieltspath.events.assessment.SpeakingGradingCompletedV1;
import com.ieltspath.events.grading.SpeakingGradeCompletedV1;
import com.ieltspath.events.grading.SpeakingGradeRequestedV1;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Translates between the Speaking of an attempt and the contract of grading-service. */
public final class SpeakingGradeContract {
    /** Ends the routing key of the results Assessment asked for. */
    public static final String REQUESTER = "assessment";
    private static final String SOURCE = "assessment-service";
    /** The codes the rules for ungraded Speaking know: some go to an examiner, a silent or lost recording does not. */
    private static final Set<String> KNOWN_FAILURES = Set.of(SpeakingGradeCompletedV1.NO_SPEECH,
            SpeakingGradeCompletedV1.RECORDING_UNAVAILABLE, SpeakingGradeCompletedV1.NOT_CONFIGURED,
            SpeakingGradeCompletedV1.SPEECH_FAILED, SpeakingGradeCompletedV1.RUBRIC_UNAVAILABLE,
            SpeakingGradeCompletedV1.TRANSCRIPT_TOO_LONG, SpeakingGradeCompletedV1.LLM_FAILED,
            SpeakingGradeCompletedV1.INVALID_RESULT, SpeakingGradeCompletedV1.GRADING_FAILED);

    private SpeakingGradeContract() { }

    /** A test is graded on its answers alone: the learner's history is neither needed nor sent. */
    static SpeakingGradeRequestedV1 toRequest(UUID attemptId, UUID userId, List<RecordingItem> recordings, Instant now) {
        return new SpeakingGradeRequestedV1(UUID.randomUUID(), SpeakingGradeRequestedV1.EVENT_TYPE, now, SOURCE,
                new SpeakingGradeRequestedV1.Data(REQUESTER, attemptId, attemptId, userId, SpeakingGradeRequestedV1.PART,
                        true, numbered(recordings), null, List.of()));
    }

    /**
     * By part, then by question. Two sections may hold the same part (Part 1 on two topics) and both count their questions
     * from 1, while the contract needs every question of a part to have its own number, so the count goes on.
     */
    private static List<SpeakingGradeRequestedV1.Recording> numbered(List<RecordingItem> recordings) {
        List<SpeakingGradeRequestedV1.Recording> numbered = new ArrayList<>();
        int part = 0;
        int question = 0;
        for (RecordingItem item : recordings.stream().sorted(Comparator.comparingInt(RecordingItem::partNo)
                .thenComparingInt(RecordingItem::questionNo)).toList()) {
            question = item.partNo() == part ? Math.max(question + 1, item.questionNo()) : item.questionNo();
            part = item.partNo();
            numbered.add(new SpeakingGradeRequestedV1.Recording(part, question, item.question(), item.objectKey()));
        }
        return numbered;
    }

    /** What Assessment keeps of a grade: the band and a short comment per criterion. Learning keeps the full detail. */
    public static SpeakingGradingCompletedV1 toResult(SpeakingGradeCompletedV1 answer) {
        var data = answer.data();
        var grade = SpeakingGradeCompletedV1.GRADED.equals(data.status()) ? data.grade() : null;
        SpeakingGradingCompletedV1.Data result;
        if (grade == null || grade.overallBand() == null) {
            result = new SpeakingGradingCompletedV1.Data(data.subjectId(), data.userId(), SpeakingGradeCompletedV1.FAILED,
                    null, List.of(), null, null, null, failureCode(data.failureCode()));
        } else {
            result = new SpeakingGradingCompletedV1.Data(data.subjectId(), data.userId(), SpeakingGradeCompletedV1.GRADED,
                    grade.overallBand(), grade.criteria().stream().map(criterion -> new SpeakingGradingCompletedV1.Criterion(
                            criterion.code(), criterion.band(), criterion.comment())).toList(), grade.summary(),
                    grade.rubricCode(), grade.rubricVersion(), null);
        }
        return new SpeakingGradingCompletedV1(answer.eventId(), SpeakingGradingCompletedV1.EVENT_TYPE, answer.occurredAt(),
                answer.source(), result);
    }

    private static String failureCode(String code) {
        return code != null && KNOWN_FAILURES.contains(code) ? code : SpeakingGradeCompletedV1.GRADING_FAILED;
    }
}
