package com.ieltspath.assessment.application.usecase;

import com.ieltspath.assessment.application.port.*;
import com.ieltspath.assessment.application.query.GradingSearchFilter;
import com.ieltspath.assessment.application.service.ExaminerQaService.NamedExaminerQuality;
import com.ieltspath.search.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Set;
import java.util.UUID;

@Service
@Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
public class SearchAssessmentUseCase {
    private final AssessmentSearchStore store;
    public SearchAssessmentUseCase(AssessmentSearchStore store) { this.store = store; }
    public AssessmentSearchStore.QueueResult queue(UUID principal, AssessmentSearchStore.QueueView view,
                                                   SearchRequest request, GradingSearchFilter filter, String mode) {
        GradingSearchFilter.allowed(mode, Set.of("HUMAN"));
        return store.queue(principal, view, request.withSort(view == AssessmentSearchStore.QueueView.QA_MINE ? "CLAIMED_ASC" : "DUE_FIRST",
                view == AssessmentSearchStore.QueueView.QA_MINE ? Set.of("CLAIMED_ASC", "DUE_FIRST", "DUE_LAST", "CREATED_ASC", "CREATED_DESC")
                        : Set.of("DUE_FIRST", "DUE_LAST", "CREATED_ASC", "CREATED_DESC", "ATTENTION_FIRST")), filter);
    }
    public CursorPage<ExaminerHistoryStore.Item> completed(UUID principal, SearchRequest request, GradingSearchFilter filter) {
        return store.completed(principal, request.withSort("COMPLETED_DESC", Set.of("COMPLETED_DESC", "COMPLETED_ASC")), filter);
    }
    public CursorPage<NamedExaminerQuality> quality(UUID principal, SearchRequest request) {
        return store.quality(principal, request.withSort("DIFFERENCE_DESC", Set.of("DIFFERENCE_DESC", "COUNT_DESC", "RATE_DESC", "NAME_ASC")));
    }
}
