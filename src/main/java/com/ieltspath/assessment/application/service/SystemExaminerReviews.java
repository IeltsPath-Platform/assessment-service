package com.ieltspath.assessment.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.application.port.TestExaminerReviewStore;
import com.ieltspath.assessment.application.port.PlacementSpeakingGradeStore;
import com.ieltspath.assessment.application.port.MockExaminerStore;
import com.ieltspath.assessment.domain.vo.AttemptType;
import com.ieltspath.assessment.domain.aggregate.AssessmentAttempt;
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
    private static final Set<String> GATES=Set.of("TOPIC_GATE","COURSE_GATE","OFFICIAL_PRACTICE","PLACEMENT","MOCK");
    private static final Set<String> SPEAKING_FAILURES=Set.of("NOT_CONFIGURED","SPEECH_FAILED","RUBRIC_UNAVAILABLE",
            "TRANSCRIPT_TOO_LONG","LLM_FAILED","GRADING_FAILED","INVALID_RESULT","TIMEOUT");
    private final TestExaminerReviewStore store;
    private final HumanReviewService reviews;
    private final AssessmentResultRepository results;
    private final ObjectMapper json;
    private final PlacementSpeakingGradeStore speakingGrades;
    private final MockExaminerStore mockReviews;
    public SystemExaminerReviews(TestExaminerReviewStore store, HumanReviewService reviews,
                                 AssessmentResultRepository results, ObjectMapper json, PlacementSpeakingGradeStore speakingGrades,
                                 MockExaminerStore mockReviews) {
        this.store=store; this.reviews=reviews; this.results=results; this.json=json;
        this.speakingGrades=speakingGrades;
        this.mockReviews=mockReviews;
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
        boolean mock="MOCK".equals(essay.attemptType());
        UUID existing=existing(essay.attemptId(),essay.itemId(),"WRITING",mock);
        if (existing != null) return existing;
        var prompt=json.createObjectNode();
        prompt.put("stem",essay.question().path("stem").asText(""));
        prompt.set("images",essay.question().has("images") ? essay.question().get("images") : json.createArrayNode());
        var rubric=json.createObjectNode().put("code","IELTS_WRITING").put("version",1);
        rubric.set("criteria",json.createArrayNode());
        String task=essay.answer().path("answerSpec").path("task").asText("TASK_2");
        UUID request=requestId(essay.attemptId(),essay.itemId().toString(),mock);
        var review=reviews.create(new HumanReviewStore.CreateReview(request,essay.learnerId(),submissionId,mock ? "MOCK" : "TEST",
                "WRITING",task,prompt,essay.text(),rubric,null,null,reason));
        link(review.reviewSubmissionId(),essay.attemptId(),essay.itemId(),"WRITING",mock);
        return review.reviewSubmissionId();
    }

    public static boolean recoverablePlacementSpeaking(String reason) {
        return reason != null && SPEAKING_FAILURES.contains(reason);
    }

    /** A single examiner hears the whole submitted Speaking section, with keys owned by this learner. */
    @Transactional
    public UUID speaking(AssessmentAttempt attempt, String reason) {
        results.lockForAttempt(attempt.getId());
        boolean mock=attempt.getAttemptType()==AttemptType.MOCK;
        UUID existing=existing(attempt.getId(),null,"SPEAKING",mock);
        if (existing != null) return existing;
        var items=speakingGrades.recordings(attempt.getId(),attempt.getUserId());
        if (items.isEmpty()) return null;
        var recordings=json.createArrayNode();
        items.forEach(item -> recordings.addObject().put("partNo",item.partNo()).put("questionNo",item.questionNo())
                .put("question",item.question()).put("objectKey",item.objectKey()).put("durationMs",0));
        var prompt=json.createObjectNode().put("stem",mock ? "Thi thử IELTS Speaking" : "Bài kiểm tra đầu vào Speaking");
        var rubric=json.createObjectNode().put("code","IELTS_SPEAKING").put("version",1);
        rubric.putArray("criteria");
        UUID request=requestId(attempt.getId(),"speaking",mock);
        var review=reviews.create(new HumanReviewStore.CreateReview(request,attempt.getUserId(),items.getFirst().submissionId(),
                mock ? "MOCK" : "TEST","SPEAKING",null,prompt,null,rubric,recordings,null,EssayGradingHandOver.reason(reason)));
        link(review.reviewSubmissionId(),attempt.getId(),null,"SPEAKING",mock);
        return review.reviewSubmissionId();
    }

    private UUID existing(UUID attempt, UUID item, String skill, boolean mock) {
        if (mock) return mockReviews.reviews(attempt).stream()
                .filter(r -> skill.equals(r.skill()) && java.util.Objects.equals(item,r.attemptItemId()))
                .map(MockExaminerStore.Review::reviewSubmissionId).findFirst().orElse(null);
        return store.forAttempt(attempt).stream()
                .filter(r -> skill.equals(r.skill()) && java.util.Objects.equals(item,r.itemId()))
                .map(TestExaminerReviewStore.Review::reviewId).findFirst().orElse(null);
    }

    private void link(UUID review, UUID attempt, UUID item, String skill, boolean mock) {
        if (mock) mockReviews.link(review,attempt,skill,item,null);
        else store.link(review,attempt,item,skill);
    }

    private static UUID requestId(UUID attempt, String item, boolean mock) {
        return UUID.nameUUIDFromBytes(((mock ? "mock-fallback:" : "test-review:")+attempt+":"+item)
                .getBytes(StandardCharsets.UTF_8));
    }
}
