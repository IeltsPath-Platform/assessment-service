package com.ieltspath.assessment.application.service;

import com.ieltspath.assessment.application.port.EssayGradeComparisonStore;
import com.ieltspath.assessment.application.port.TestExaminerReviewStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.UUID;

@Service
public class TestExaminerResultService {
    private final TestExaminerReviewStore reviews;
    private final EssayGradeComparisonStore comparisons;
    private final ExaminerQaService qa;
    private final AttemptGradingRouter assembler;
    public TestExaminerResultService(TestExaminerReviewStore reviews, EssayGradeComparisonStore comparisons,
                                     ExaminerQaService qa, AttemptGradingRouter assembler) {
        this.reviews=reviews; this.comparisons=comparisons; this.qa=qa; this.assembler=assembler;
    }
    /**
     * True when the review belongs to a placement test. Its learner is told once the whole result is ready, so the finished
     * review itself is not announced.
     */
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean isPlacementReview(UUID reviewId) {
        return reviews.find(reviewId).map(review -> assembler.isPlacement(review.attemptId())).orElse(false);
    }

    /** True means the review belongs to a test and must not be announced as a Learning practice submission. */
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean onReviewFinished(UUID reviewId) {
        var found=reviews.find(reviewId);
        if (found.isEmpty()) return false;
        var review=found.get();
        if (review.done()) {
            if ("WRITING".equals(review.skill())) {
                comparisons.recordStandaloneExaminer(review.submissionId(),review.band(),review.criteria(),review.errorCodes(),review.examinerId());
                qa.sampleCompletedEssays(List.of(review.submissionId()));
            }
            assembler.completeIfGraded(review.attemptId());
        }
        return true;
    }
}
