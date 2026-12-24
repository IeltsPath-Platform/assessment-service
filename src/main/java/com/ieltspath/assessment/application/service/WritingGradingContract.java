package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.result.EssayGradeResult;
import com.ieltspath.events.grading.WritingGradeV1;
import com.ieltspath.events.grading.WritingGradingCompletedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Translates between the essays of an attempt and the contract of grading-service, which grades one essay per request. */
public final class WritingGradingContract {
    /** Ends the routing key of the results Assessment asked for. */
    public static final String REQUESTER = "assessment";
    private static final String SOURCE = "assessment-service";
    private static final Set<String> TASKS = Set.of("TASK_1", "TASK_2");
    private static final String NOT_GRADED = "GRADING_FAILED";

    private WritingGradingContract() { }

    /** A handed-in essay with what the grader needs to know about its question. */
    record Essay(UUID attemptItemId, UUID questionVersionId, String stem, String task, Integer minWords, BigDecimal passBand,
                 String chartFacts, List<UUID> knowledgePointIds, String text) { }

    /** grading-service refuses anything else without an answer, so the essay would only wait for nothing. */
    static boolean accepts(Essay essay) {
        return TASKS.contains(essay.task()) && essay.text() != null && !essay.text().isBlank()
                && essay.text().length() <= WritingGradingRequestedV1.MAX_ESSAY_CHARS;
    }

    static WritingGradingRequestedV1 toRequest(UUID attemptId, UUID userId, Essay essay,
                                               boolean countsAgainstDailyLimit, Instant now) {
        return new WritingGradingRequestedV1(UUID.randomUUID(), WritingGradingRequestedV1.EVENT_TYPE, now, SOURCE,
                new WritingGradingRequestedV1.Data(REQUESTER, essay.attemptItemId(), attemptId, userId,
                        countsAgainstDailyLimit,
                        new WritingGradingRequestedV1.Prompt(essay.questionVersionId(), essay.stem(), essay.task(),
                                essay.minWords(), null, essay.passBand(), essay.chartFacts(), essay.knowledgePointIds(),
                                null, List.of()),
                        essay.text()));
    }

    /** What Assessment keeps of a grade: the band and a short comment per criterion. Learning keeps the full detail. */
    public static EssayGradeResult toResult(WritingGradingCompletedV1.Data answer) {
        return new EssayGradeResult(answer.groupId(), answer.userId(), List.of(item(answer)));
    }

    private static EssayGradeResult.Item item(WritingGradingCompletedV1.Data answer) {
        WritingGradeV1 grade = WritingGradingCompletedV1.GRADED.equals(answer.status()) ? answer.grade() : null;
        if (grade == null || grade.overallBand() == null) {
            return new EssayGradeResult.Item(answer.subjectId(), EssayGradeResult.FAILED, null, null,
                    List.of(), List.of(), null, answer.failureCode() == null ? NOT_GRADED : answer.failureCode());
        }
        var criteria = list(grade.criteria()).stream().map(criterion -> new EssayGradeResult.Criterion(
                criterion.code(), criterion.band(), Stream.concat(list(criterion.strengths()).stream(),
                list(criterion.improvements()).stream()).collect(Collectors.joining(" ")))).toList();
        var focus = list(grade.priorities()).stream().map(WritingGradeV1.Priority::title).toList();
        return new EssayGradeResult.Item(answer.subjectId(), EssayGradeResult.GRADED, grade.overallBand(),
                grade.summary(), criteria, focus, answer.promptVersion(), null);
    }

    private static <T> List<T> list(List<T> values) {
        return values == null ? List.of() : values;
    }
}
