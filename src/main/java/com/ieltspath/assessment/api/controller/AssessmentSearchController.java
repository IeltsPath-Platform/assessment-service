package com.ieltspath.assessment.api.controller;

import com.ieltspath.assessment.application.port.*;
import com.ieltspath.assessment.application.query.GradingSearchFilter;
import com.ieltspath.assessment.application.service.ExaminerQaService.NamedExaminerQuality;
import com.ieltspath.assessment.application.usecase.SearchAssessmentUseCase;
import com.ieltspath.commonsecurity.currentuser.CurrentUserProvider;
import com.ieltspath.search.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/assessments")
public class AssessmentSearchController {
    private final SearchAssessmentUseCase search;
    private final CurrentUserProvider currentUser;
    public AssessmentSearchController(SearchAssessmentUseCase search, CurrentUserProvider currentUser) { this.search=search; this.currentUser=currentUser; }

    /** Bound request fields are validated before any query; old page-based controllers stay unchanged. */
    public record Query(String q, Integer size, String cursor, Boolean includeTotal, String sort,
                        String mode, String skill, String status, String source, String deadline,
                        String workState, String task, Instant from, Instant to, Boolean overdue) {
        private static String value(String value) { return value==null?"":value; }
        SearchRequest request() { return new SearchRequest(q,size==null?20:size,cursor,Boolean.TRUE.equals(includeTotal),sort); }
        GradingSearchFilter filters() {
            return new GradingSearchFilter(value(skill),GradingSearchFilter.statuses(status),value(source),
                    deadline!=null?deadline:Boolean.TRUE.equals(overdue)?"OVERDUE":"",value(workState),value(task),from,to);
        }
    }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    public record QueuePage(List<ExaminerQueueStore.QueueEntry> content,int size,boolean hasMore,String nextCursor,
                            Long totalElements,Map<String,Long> counts) {
        static QueuePage from(AssessmentSearchStore.QueueResult result) {
            var p=result.page(); return new QueuePage(p.content(),p.size(),p.hasMore(),p.nextCursor(),p.totalElements(),result.counts());
        }
    }
    @GetMapping("/grading-jobs/search")
    @PreAuthorize("hasRole('EXAMINER')")
    public QueuePage queue(@ModelAttribute Query query) {
        return queue(query,AssessmentSearchStore.QueueView.EXAMINER);
    }
    @GetMapping("/qa-reviews/queue/search")
    @PreAuthorize("hasRole('CONTENT_AUTHOR')")
    public QueuePage qaQueue(@ModelAttribute Query query) { return queue(query,AssessmentSearchStore.QueueView.QA_QUEUE); }
    @GetMapping("/qa-reviews/mine/search")
    @PreAuthorize("hasRole('CONTENT_AUTHOR')")
    public QueuePage qaMine(@ModelAttribute Query query) { return queue(query,AssessmentSearchStore.QueueView.QA_MINE); }
    private QueuePage queue(Query query,AssessmentSearchStore.QueueView view) {
        return QueuePage.from(search.queue(currentUser.requireUserId(),view,query.request(),query.filters(),query.mode()==null?"HUMAN":query.mode()));
    }
    @GetMapping("/examiners/me/completed/search")
    @PreAuthorize("hasRole('EXAMINER')")
    public CursorPage<ExaminerHistoryStore.Item> completed(@ModelAttribute Query query) {
        return search.completed(currentUser.requireUserId(),query.request(),query.filters());
    }
    @GetMapping("/admin/examiner-quality/search")
    @PreAuthorize("hasRole('CONTENT_AUTHOR')")
    public CursorPage<NamedExaminerQuality> quality(@ModelAttribute Query query) {
        return search.quality(currentUser.requireUserId(),query.request());
    }
}
