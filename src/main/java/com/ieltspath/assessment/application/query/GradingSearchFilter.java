package com.ieltspath.assessment.application.query;

import com.ieltspath.search.InvalidSearchException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Validated public filters; no learner identity is searchable in blind grading. */
public record GradingSearchFilter(String skill, List<String> statuses, String source, String deadline,
                                  String workState, String task, Instant from, Instant to) {
    public GradingSearchFilter {
        allowed(skill, Set.of("", "WRITING", "SPEAKING"));
        allowed(source, Set.of("", "LESSON", "PRACTICE", "TEST", "MOCK", "PLACEMENT", "OFFICIAL_PRACTICE", "TOPIC_GATE", "COURSE_GATE"));
        allowed(deadline, Set.of("", "DUE_SOON", "OVERDUE", "ON_TIME"));
        allowed(workState, Set.of("", "QUEUED", "PROCESSING"));
        allowed(task, Set.of("", "TASK_1", "TASK_2", "SHORT"));
        if (statuses == null || statuses.isEmpty()) statuses = List.of("QUEUED", "PROCESSING");
        statuses = statuses.stream().distinct().sorted().toList();
        for (String status : statuses) allowed(status, Set.of("QUEUED", "PROCESSING", "COMPLETED", "FAILED", "CANCELLED"));
        if (from != null && to != null && !from.isBefore(to))
            throw new InvalidSearchException("INVALID_RANGE", "Ngày kết thúc phải sau ngày bắt đầu.");
    }
    public static List<String> statuses(String status) { return status == null || status.isEmpty() ? List.of() : Arrays.asList(status.split(",", -1)); }
    public static void allowed(String value, Set<String> choices) {
        if (value == null || !choices.contains(value)) throw new InvalidSearchException("INVALID_FILTER", "Bộ lọc tìm kiếm không hợp lệ.");
    }
}
