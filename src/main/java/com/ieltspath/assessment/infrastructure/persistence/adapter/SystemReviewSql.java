package com.ieltspath.assessment.infrastructure.persistence.adapter;

/** The same pool membership predicate is used by all grading projections and mutations. */
final class SystemReviewSql {
    private SystemReviewSql() {}

    static String belongsToPool(String alias) {
        return "(" + alias + ".grading_mode='HUMAN' AND " + alias + ".human_review_submission_id IS NOT NULL AND "
                + alias + ".requested_examiner_id IS NULL AND " + alias
                + ".reason IN ('LLM_FAILED','LLM_QUOTA','LLM_NOT_CONFIGURED','COURSE_GATE_POLICY'))";
    }

    static String learnerFallback(String job, String review) {
        return "(" + belongsToPool(job) + " AND " + review + ".source IN ('LESSON','PRACTICE'))";
    }
}
