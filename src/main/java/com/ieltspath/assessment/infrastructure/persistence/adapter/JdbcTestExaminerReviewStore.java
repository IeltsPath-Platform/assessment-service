package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.TestExaminerReviewStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import java.sql.Array;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcTestExaminerReviewStore implements TestExaminerReviewStore {
    private static final String LEGACY_JOBS = """
            FROM grading_jobs j JOIN learner_submissions l ON l.id=j.submission_id
            JOIN attempt_items i ON i.id=l.attempt_item_id JOIN attempt_sections s ON s.id=i.attempt_section_id
            JOIN assessment_attempts a ON a.id=s.attempt_id
            WHERE j.grading_mode='HUMAN' AND j.status IN ('QUEUED','PROCESSING')
              AND j.reason IN ('LLM_FAILED','LLM_QUOTA','LLM_NOT_CONFIGURED','COURSE_GATE_POLICY')
            """;
    private static final String REVIEWS = """
            SELECT t.review_submission_id,t.attempt_id,t.attempt_item_id,h.source_submission_id,h.learner_id,
                CASE WHEN j.status='COMPLETED' THEN 'DONE' ELSE 'PENDING' END AS status,
                h.band,h.criteria::text,h.error_codes,h.feedback,j.assigned_examiner_id,t.skill
            FROM test_examiner_reviews t JOIN human_review_submissions h ON h.id=t.review_submission_id
            JOIN grading_jobs j ON j.human_review_submission_id=h.id
            """;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public JdbcTestExaminerReviewStore(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc=jdbc; this.json=json; }

    @Override public Optional<Essay> essay(UUID submissionId) {
        return jdbc.query("""
                SELECT l.id,s.attempt_id,i.id AS item_id,l.user_id,a.attempt_type,l.text_payload,
                    i.question_snapshot::text,i.answer_snapshot::text
                FROM learner_submissions l JOIN attempt_items i ON i.id=l.attempt_item_id
                JOIN attempt_sections s ON s.id=i.attempt_section_id JOIN assessment_attempts a ON a.id=s.attempt_id
                WHERE l.id=? AND l.skill='WRITING' AND l.status='SUBMITTED'
                """, (r,n) -> new Essay(r.getObject("id",UUID.class),r.getObject("attempt_id",UUID.class),
                r.getObject("item_id",UUID.class),r.getObject("user_id",UUID.class),r.getString("attempt_type"),
                r.getString("text_payload"),parse(r.getString("question_snapshot")),parse(r.getString("answer_snapshot"))),
                submissionId).stream().findFirst();
    }
    @Override public void link(UUID reviewId, UUID attemptId, UUID itemId, String skill) {
        jdbc.update("INSERT INTO test_examiner_reviews(review_submission_id,attempt_id,attempt_item_id,skill) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",
                reviewId,attemptId,itemId,skill);
    }
    @Override public List<Review> forAttempt(UUID attemptId) { return jdbc.query(REVIEWS + " WHERE t.attempt_id=?", row(),attemptId); }
    @Override public java.util.Map<UUID, Marks> marksForAttempt(UUID attemptId) {
        java.util.Map<UUID, Marks> marks = new java.util.HashMap<>();
        jdbc.query("""
                SELECT h.id,h.essay_text,h.annotations::text AS annotations,h.speaking_detail::text AS speaking_detail,
                    h.recordings::text AS recordings
                FROM test_examiner_reviews t JOIN human_review_submissions h ON h.id=t.review_submission_id
                JOIN grading_jobs j ON j.human_review_submission_id=h.id
                WHERE t.attempt_id=? AND j.status='COMPLETED'
                """, (org.springframework.jdbc.core.RowCallbackHandler) rs -> marks.put(rs.getObject("id",UUID.class),
                new Marks(rs.getString("essay_text"), readJson(rs.getString("annotations")),
                        readJson(rs.getString("speaking_detail")), questions(readJson(rs.getString("recordings"))))), attemptId);
        return marks;
    }
    @Override public Optional<String> recordingKey(UUID reviewId, int index) {
        if (index < 0) return Optional.empty();
        return jdbc.query("SELECT h.recordings->(?::int)->>'objectKey' AS object_key FROM human_review_submissions h WHERE h.id=?",
                (r,n) -> r.getString("object_key"), index, reviewId).stream().filter(java.util.Objects::nonNull).findFirst();
    }
    /** Only the question of each recording: the storage keys stay on the server. */
    private static List<String> questions(JsonNode recordings) {
        if (recordings == null || !recordings.isArray()) return List.of();
        List<String> questions = new java.util.ArrayList<>();
        recordings.forEach(recording -> questions.add(recording.path("question").asText("")));
        return questions;
    }
    private JsonNode readJson(String raw) {
        if (raw == null) return null;
        try { return json.readTree(raw); } catch (Exception unreadable) { return null; }
    }
    @Override public Optional<Review> find(UUID reviewId) {
        return jdbc.query(REVIEWS + " WHERE t.review_submission_id=?",row(),reviewId).stream().findFirst();
    }
    @Override public boolean hasPendingCourseTest(UUID learnerId, UUID packageVersionId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM assessment_attempts a
                    JOIN test_examiner_reviews t ON t.attempt_id=a.id
                    JOIN grading_jobs j ON j.human_review_submission_id=t.review_submission_id
                    WHERE a.user_id=? AND a.package_version_id=? AND a.attempt_type='COURSE_GATE'
                      AND j.status IN ('QUEUED','PROCESSING'))
                """,Boolean.class,learnerId,packageVersionId));
    }
    @Override public List<UUID> legacyJobIds(int limit) {
        return jdbc.query("SELECT j.id " + LEGACY_JOBS + """
                ORDER BY CASE WHEN a.attempt_type IN ('TOPIC_GATE','COURSE_GATE','OFFICIAL_PRACTICE') THEN 0 ELSE 1 END,
                    j.created_at,j.id LIMIT ?
                """, (r,n) -> r.getObject("id",UUID.class),limit);
    }
    @Override public Optional<LegacyJob> lockLegacyJob(UUID jobId) {
        return jdbc.query("SELECT j.id,s.attempt_id,i.id AS item_id,l.id AS submission_id,a.attempt_type,j.reason "
                + LEGACY_JOBS + " AND j.id=? FOR UPDATE OF j SKIP LOCKED",
                (r,n) -> new LegacyJob(r.getObject("id",UUID.class),r.getObject("attempt_id",UUID.class),
                r.getObject("item_id",UUID.class),r.getObject("submission_id",UUID.class),r.getString("attempt_type"),r.getString("reason")),jobId)
                .stream().findFirst();
    }
    @Override public void cancelLegacy(UUID jobId) {
        jdbc.update("UPDATE grading_jobs SET status='CANCELLED' WHERE id=? AND status IN ('QUEUED','PROCESSING')",jobId);
    }
    private RowMapper<Review> row() {
        return (r,n) -> {
            Array array=r.getArray("error_codes");
            List<String> codes=List.of();
            if (array!=null) {
                try { codes=Arrays.stream((Object[])array.getArray()).map(Object::toString).toList(); }
                finally { array.free(); }
            }
            return new Review(r.getObject("review_submission_id",UUID.class),r.getObject("attempt_id",UUID.class),
                    r.getObject("attempt_item_id",UUID.class),r.getObject("source_submission_id",UUID.class),
                    r.getObject("learner_id",UUID.class),r.getString("status"),r.getBigDecimal("band"),
                    parse(r.getString("criteria")),codes,r.getString("feedback"),r.getObject("assigned_examiner_id",UUID.class),r.getString("skill"));
        };
    }
    private JsonNode parse(String value) {
        if (value==null) return null;
        try { return json.readTree(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Dữ liệu bài thi đã lưu không hợp lệ.",e); }
    }
}
