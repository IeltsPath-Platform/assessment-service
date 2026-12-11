package com.ieltspath.assessment.application.port;

import com.ieltspath.assessment.application.query.GradingSearchFilter;
import com.ieltspath.assessment.application.service.ExaminerQaService.NamedExaminerQuality;
import com.ieltspath.search.*;
import java.util.Map;
import java.util.UUID;

public interface AssessmentSearchStore {
    enum QueueView { EXAMINER, QA_QUEUE, QA_MINE }
    record QueueResult(CursorPage<ExaminerQueueStore.QueueEntry> page, Map<String, Long> counts) {}
    QueueResult queue(UUID principal, QueueView view, SearchRequest request, GradingSearchFilter filter);
    CursorPage<ExaminerHistoryStore.Item> completed(UUID examiner, SearchRequest request, GradingSearchFilter filter);
    CursorPage<NamedExaminerQuality> quality(UUID principal, SearchRequest request);
}
