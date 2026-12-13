package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.ieltspath.assessment.application.port.MockExaminerStore;
import com.ieltspath.assessment.application.result.PlacementResult;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcMockExaminerStore implements MockExaminerStore {
    private final NamedParameterJdbcTemplate jdbc;

    public JdbcMockExaminerStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Essay> gradedEssays(UUID attemptId, UUID userId) {
        return jdbc.query("""
                SELECT ai.id AS item_id, ls.id AS submission_id,
                       COALESCE(ai.answer_snapshot->'answerSpec'->>'task', 'TASK_2') AS task,
                       COALESCE(ai.question_snapshot->>'stem', '') AS prompt, ls.text_payload, gj.llm_band,
                       (ai.question_snapshot->'images')::text AS images
                FROM grading_jobs gj
                JOIN learner_submissions ls ON ls.id = gj.submission_id
                JOIN attempt_items ai ON ai.id = ls.attempt_item_id
                JOIN attempt_sections ase ON ase.id = ai.attempt_section_id
                JOIN assessment_attempts a ON a.id = ase.attempt_id
                WHERE a.id = :attempt AND a.user_id = :user AND gj.grading_mode = 'AI' AND gj.status = 'COMPLETED'
                  AND gj.llm_band IS NOT NULL AND ls.skill = 'WRITING' AND ls.text_payload IS NOT NULL
                ORDER BY ase.sort_order, ai.sort_order
                """, Map.of("attempt", attemptId, "user", userId), (row, index) -> new Essay(
                row.getObject("item_id", UUID.class), row.getObject("submission_id", UUID.class), row.getString("task"),
                row.getString("prompt"), row.getString("text_payload"), row.getBigDecimal("llm_band"),
                row.getString("images")));
    }

    @Override
    public void link(UUID reviewSubmissionId, UUID attemptId, String skill, UUID attemptItemId, UUID creditKey) {
        jdbc.update("""
                INSERT INTO mock_examiner_reviews (review_submission_id, attempt_id, skill, attempt_item_id, credit_key)
                VALUES (:review, :attempt, :skill, :item, :credit)
                ON CONFLICT (review_submission_id) DO NOTHING
                """, new MapSqlParameterSource("review", reviewSubmissionId).addValue("attempt", attemptId)
                .addValue("skill", skill).addValue("item", attemptItemId, Types.OTHER).addValue("credit", creditKey, Types.OTHER));
    }

    @Override
    public List<Review> reviews(UUID attemptId) {
        return jdbc.query("""
                SELECT m.review_submission_id, j.id AS job_id, m.attempt_item_id, m.skill, h.task, m.credit_key,
                       j.status, COALESCE(j.assigned_examiner_id,j.requested_examiner_id) AS examiner_id,
                       h.band, h.feedback, h.criteria::text, j.requested_at, j.examiner_changes
                FROM mock_examiner_reviews m
                JOIN human_review_submissions h ON h.id = m.review_submission_id
                JOIN grading_jobs j ON j.human_review_submission_id = h.id
                WHERE m.attempt_id = :attempt
                ORDER BY m.skill, h.task, m.created_at
                """, Map.of("attempt", attemptId), (row, index) -> new Review(
                row.getObject("review_submission_id", UUID.class), row.getObject("job_id", UUID.class),
                row.getObject("attempt_item_id", UUID.class), row.getString("skill"), row.getString("task"),
                row.getObject("credit_key", UUID.class), row.getString("status"),
                row.getObject("examiner_id", UUID.class), row.getBigDecimal("band"), row.getString("feedback"),
                row.getTimestamp("requested_at") == null ? null : row.getTimestamp("requested_at").toInstant(),
                row.getInt("examiner_changes"), row.getString("criteria")));
    }

    @Override
    public Map<UUID, PlacementResult.ExaminerMarks> marksForAttempt(UUID attemptId) {
        Map<UUID, PlacementResult.ExaminerMarks> marks = new java.util.HashMap<>();
        jdbc.query("""
                SELECT h.id, h.essay_text, h.annotations::text AS annotations, h.speaking_detail::text AS speaking_detail,
                       h.recordings::text AS recordings, array_to_json(h.error_codes)::text AS error_codes
                FROM mock_examiner_reviews m
                JOIN human_review_submissions h ON h.id = m.review_submission_id
                JOIN grading_jobs j ON j.human_review_submission_id = h.id
                WHERE m.attempt_id = :attempt AND j.status = 'COMPLETED'
                """, Map.of("attempt", attemptId), (org.springframework.jdbc.core.RowCallbackHandler) row -> {
            List<String> codes = new java.util.ArrayList<>();
            var stored = readJson(row.getString("error_codes"));
            if (stored != null) stored.forEach(code -> codes.add(code.asText()));
            List<String> questions = new java.util.ArrayList<>();
            var recordings = readJson(row.getString("recordings"));
            if (recordings != null) recordings.forEach(recording -> questions.add(recording.path("question").asText("")));
            marks.put(row.getObject("id", UUID.class), new PlacementResult.ExaminerMarks(row.getString("essay_text"),
                    readJson(row.getString("annotations")), codes, readJson(row.getString("speaking_detail")), questions));
        });
        return marks;
    }

    @Override
    public Optional<String> recordingKey(UUID reviewSubmissionId, int index) {
        if (index < 0) return Optional.empty();
        return jdbc.query("SELECT h.recordings->CAST(:index AS int)->>'objectKey' AS object_key FROM human_review_submissions h WHERE h.id = :id",
                Map.of("index", index, "id", reviewSubmissionId), (row, i) -> row.getString("object_key"))
                .stream().filter(java.util.Objects::nonNull).findFirst();
    }

    private static com.fasterxml.jackson.databind.JsonNode readJson(String raw) {
        if (raw == null) return null;
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(raw);
        } catch (Exception unreadable) {
            return null;
        }
    }

    @Override
    public List<Target> targetsOfJobs(List<UUID> jobIds) {
        if (jobIds.isEmpty()) return List.of();
        return jdbc.query("""
                SELECT DISTINCT m.attempt_id, m.skill FROM mock_examiner_reviews m
                JOIN grading_jobs j ON j.human_review_submission_id = m.review_submission_id
                WHERE j.id IN (:ids)
                """, Map.of("ids", jobIds),
                (row, index) -> new Target(row.getObject("attempt_id", UUID.class), row.getString("skill")));
    }

    @Override
    public Optional<Target> targetOf(UUID reviewSubmissionId) {
        return jdbc.query("SELECT attempt_id, skill FROM mock_examiner_reviews WHERE review_submission_id = :review",
                Map.of("review", reviewSubmissionId),
                (row, index) -> new Target(row.getObject("attempt_id", UUID.class), row.getString("skill")))
                .stream().findFirst();
    }
}
