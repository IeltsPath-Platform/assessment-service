package com.ieltspath.assessment.application.result;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** What the grader answered for essays of one attempt: a band and short comments each; the detail stays in Learning. */
public record EssayGradeResult(UUID attemptId, UUID userId, List<Item> items) {
    public static final String GRADED = "GRADED";
    public static final String FAILED = "FAILED";

    public EssayGradeResult { items = items == null ? List.of() : List.copyOf(items); }

    /** {@code band} and the comments are set only when {@code status} is {@code GRADED}. */
    public record Item(UUID attemptItemId, String status, BigDecimal band, String summary, List<Criterion> criteria,
                       List<String> focus, String promptVersion, String failureCode) {
        public Item {
            criteria = criteria == null ? List.of() : List.copyOf(criteria);
            focus = focus == null ? List.of() : List.copyOf(focus);
        }
    }

    public record Criterion(String code, BigDecimal band, String comment) { }
}
