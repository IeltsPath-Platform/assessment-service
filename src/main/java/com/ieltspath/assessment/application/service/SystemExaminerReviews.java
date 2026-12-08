package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.application.port.TestExaminerReviewStore;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.repository.AssessmentResultRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

/** Builds independent reviews from frozen test data without contacting another service. */
@Service
public class SystemExaminerReviews {
    private static final Set<String> GATES=Set.of("TOPIC_GATE","COURSE_GATE","OFFICIAL_PRACTICE");
    private final TestExaminerReviewStore store;
    private final HumanReviewService reviews;
    private final AssessmentResultRepository results;
    private final ObjectMapper json;
    public SystemExaminerReviews(TestExaminerReviewStore store, HumanReviewService reviews,
                                 AssessmentResultRepository results, ObjectMapper json) {
        this.store=store; this.reviews=reviews; this.results=results; this.json=json;
    }
    /** Reads the frozen submission so blank answers never create examiner work. */
    public boolean hasContent(UUID submissionId) {
        return store.essay(submissionId).map(essay -> essay.text() != null && !essay.text().isBlank()).orElse(false);
    }

    public boolean coursePolicy(UUID submissionId) {
        return store.essay(submissionId).map(essay -> "COURSE_GATE".equals(essay.attemptType())).orElse(false);
    }

    /** Returns null for a blank answer: omissions earn zero and create no examiner work. */
    @Transactional
    public UUID essay(UUID submissionId, String reason) {
        var essay=store.essay(submissionId).orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy bài viết đã nộp."));
        if (!GATES.contains(essay.attemptType())) throw new IllegalArgumentException("Loại bài thi chưa hỗ trợ chuyển giáo viên.");
        if (essay.text()==null || essay.text().isBlank()) return null;
        results.lockForAttempt(essay.attemptId());
        var existing=store.forAttempt(essay.attemptId()).stream().filter(r -> essay.itemId().equals(r.itemId())).findFirst();
        if (existing.isPresent()) return existing.get().reviewId();
        var prompt=json.createObjectNode();
        prompt.put("stem",essay.question().path("stem").asText(""));
        prompt.set("images",essay.question().has("images") ? essay.question().get("images") : json.createArrayNode());
        var rubric=json.createObjectNode().put("code","IELTS_WRITING").put("version",1);
        rubric.set("criteria",json.createArrayNode());
        String task=essay.answer().path("answerSpec").path("task").asText("TASK_2");
        UUID request=UUID.nameUUIDFromBytes(("test-review:"+essay.attemptId()+":"+essay.itemId()).getBytes(StandardCharsets.UTF_8));
        var review=reviews.create(new HumanReviewStore.CreateReview(request,essay.learnerId(),submissionId,"TEST",
                "WRITING",task,prompt,essay.text(),rubric,null,null,reason));
        store.link(review.reviewSubmissionId(),essay.attemptId(),essay.itemId(),"WRITING");
        return review.reviewSubmissionId();
    }
}
