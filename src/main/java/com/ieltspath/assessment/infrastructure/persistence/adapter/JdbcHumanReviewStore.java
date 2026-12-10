package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.domain.exception.AssessmentAccessDeniedException;
import com.ieltspath.assessment.domain.exception.AssessmentNotFoundException;
import com.ieltspath.assessment.domain.exception.InvalidAssessmentStateException;
import com.ieltspath.assessment.domain.exception.RevisionConflictException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcHumanReviewStore implements HumanReviewStore {
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;

    public JdbcHumanReviewStore(NamedParameterJdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public Review create(CreateReview review) {
        boolean fallback = review.examinerId() == null && review.systemReason() != null
                && ("LESSON".equals(review.source()) || "PRACTICE".equals(review.source()));
        var source = new MapSqlParameterSource("source", review.sourceSubmissionId())
                .addValue("request", review.requestId());
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(CAST(:source AS text), 0))", source, row -> { });
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM human_review_submissions WHERE request_id=:request)",
                source, Boolean.class))) return resolveConflict(review);
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM human_review_submissions "
                + "WHERE source_submission_id=:source AND NOT fallback_closed)", source, Boolean.class))) {
            throw new RevisionConflictException("Bài viết này đã có yêu cầu chấm bởi giám khảo.");
        }
        // Pool request, review and job share an id so consumers can correlate expiry without a remote read.
        UUID id = fallback ? review.requestId() : UUID.randomUUID();
        List<UUID> inserted = jdbc.query("""
                INSERT INTO human_review_submissions(id,request_id,learner_id,source_submission_id,source,skill,task,
                    prompt_snapshot,essay_text,rubric_snapshot,recordings)
                VALUES (:id,:requestId,:learnerId,:sourceSubmissionId,:source,:skill,:task,CAST(:prompt AS jsonb),
                    :essay,CAST(:rubric AS jsonb),CAST(:recordings AS jsonb))
                ON CONFLICT DO NOTHING RETURNING id
                """, params(review, id), (row, index) -> row.getObject("id", UUID.class));
        if (inserted.isEmpty()) return resolveConflict(review);

        jdbc.update("""
                INSERT INTO grading_jobs(id,submission_id,human_review_submission_id,user_id,skill,grading_mode,
                    status,idempotency_key,reason,requested_examiner_id,requested_at)
                VALUES (:jobId,NULL,:submissionId,:learnerId,:skill,'HUMAN','QUEUED',:key,:reason,
                    :examiner,CASE WHEN CAST(:examiner AS uuid) IS NULL THEN NULL ELSE CURRENT_TIMESTAMP END)
                """, new MapSqlParameterSource().addValue("jobId", fallback ? id : UUID.randomUUID()).addValue("submissionId", id)
                .addValue("learnerId", review.learnerId()).addValue("key", "human-review:" + review.requestId())
                .addValue("skill", review.skill()).addValue("examiner", review.examinerId())
                .addValue("reason", review.systemReason() == null ? "HUMAN_CREDIT" : review.systemReason()));
        jdbc.update("INSERT INTO human_reviews(id,grading_job_id,status) VALUES (:id,:jobId,'QUEUED')",
                new MapSqlParameterSource("id", UUID.randomUUID()).addValue("jobId", jobId(id)));
        return new Review(review.requestId(), id, "PENDING");
    }

    private Review resolveConflict(CreateReview review) {
        List<StoredRequest> byRequest = jdbc.query("""
                SELECT id,request_id,learner_id,source_submission_id,source,skill,task,prompt_snapshot::text AS prompt,
                       essay_text,rubric_snapshot::text AS rubric,recordings::text AS recordings,
                       (SELECT reason FROM grading_jobs WHERE human_review_submission_id=human_review_submissions.id) AS reason
                FROM human_review_submissions WHERE request_id=:requestId
                """, new MapSqlParameterSource("requestId", review.requestId()), (row, index) -> new StoredRequest(
                row.getObject("id", UUID.class), row.getObject("request_id", UUID.class),
                row.getObject("learner_id", UUID.class), row.getObject("source_submission_id", UUID.class),
                row.getString("source"), row.getString("skill"), row.getString("task"), row.getString("prompt"),
                row.getString("essay_text"), row.getString("rubric"), row.getString("recordings"), row.getString("reason")));
        if (!byRequest.isEmpty()) {
            StoredRequest stored = byRequest.getFirst();
            if (!same(stored, review)) throw new RevisionConflictException("Mã yêu cầu này đã được sử dụng cho một yêu cầu chấm bài khác.");
            return new Review(stored.requestId(), stored.id(), "PENDING");
        }
        boolean sourceExists = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM human_review_submissions WHERE source_submission_id=:sourceId)
                """, new MapSqlParameterSource("sourceId", review.sourceSubmissionId()), Boolean.class));
        if (sourceExists) throw new RevisionConflictException("Bài viết này đã có yêu cầu chấm bởi giám khảo.");
        throw new RevisionConflictException("Yêu cầu chấm bài xung đột với dữ liệu hiện có.");
    }

    private boolean same(StoredRequest stored, CreateReview request) {
        return stored.learnerId().equals(request.learnerId())
                && Objects.equals(stored.reason(), request.systemReason() == null ? "HUMAN_CREDIT" : request.systemReason())
                && stored.sourceSubmissionId().equals(request.sourceSubmissionId())
                && stored.source().equals(request.source()) && stored.skill().equals(request.skill())
                && Objects.equals(stored.task(), request.task())
                && Objects.equals(stored.essay(), request.essay())
                && jsonEquals(stored.prompt(), request.promptSnapshot())
                && (stored.rubric() == null ? request.rubric() == null
                    : request.rubric() != null && jsonEquals(stored.rubric(), request.rubric()))
                && (stored.recordings() == null ? request.recordings() == null
                    : request.recordings() != null && jsonEquals(stored.recordings(), request.recordings()));
    }

    private boolean jsonEquals(String stored, JsonNode requested) {
        try {
            return json.readTree(stored).equals(requested);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Stored human review JSON is invalid", exception);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public boolean exists(UUID requestId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM human_review_submissions WHERE request_id=:id)",
                new MapSqlParameterSource("id", requestId), Boolean.class));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ReviewResult> find(UUID reviewId, UUID learnerId) {
        return jdbc.query("""
                SELECT h.id,j.status,CASE WHEN j.status='COMPLETED'
                       THEN COALESCE(j.requested_examiner_id,j.assigned_examiner_id) ELSE j.requested_examiner_id END AS examiner_id,
                       %s AS system_sent,h.band,h.criteria::text AS criteria,h.error_codes,h.feedback,
                       h.annotations::text AS annotations,h.speaking_detail::text AS speaking_detail,
                       h.checklist::text AS checklist,h.task_point_judgments::text AS task_points,
                       (h.prompt_snapshot->'taskPoints')::text AS task_point_items
                FROM human_review_submissions h JOIN grading_jobs j ON j.human_review_submission_id=h.id
                WHERE h.id=:id AND h.learner_id=:learnerId
                """.formatted(SystemReviewSql.belongsToPool("j")), new MapSqlParameterSource("id", reviewId).addValue("learnerId", learnerId), (row, index) -> {
            String jobStatus = row.getString("status");
            String status = "COMPLETED".equals(jobStatus) ? "DONE" : "CANCELLED".equals(jobStatus) ? "CANCELLED" : "PENDING";
            UUID examiner = row.getObject("examiner_id", UUID.class);
            boolean systemSent = row.getBoolean("system_sent");
            if (!"DONE".equals(status)) return new ReviewResult(row.getObject("id", UUID.class), status,
                    null, null, null, null, null, examiner, null, null, systemSent);
            try {
                Array codes = row.getArray("error_codes");
                String marked = row.getString("annotations");
                String detail = row.getString("speaking_detail");
                String criteria = row.getString("criteria");
                String checklist = row.getString("checklist");
                return new ReviewResult(row.getObject("id", UUID.class), status, row.getBigDecimal("band"),
                        criteria == null ? null : json.readTree(criteria), codes(codes), row.getString("feedback"),
                        marked == null ? null : json.readTree(marked), examiner, detail == null ? null : json.readTree(detail),
                        checklist == null ? null : json.readTree(checklist), systemSent,
                        taskPointResults(row.getString("task_points"), row.getString("task_point_items")));
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("Stored human review criteria are invalid", exception);
            }
        }).stream().findFirst();
    }

    @Override
    @Transactional
    public Optional<Completed> complete(UUID jobId, UUID examinerId, BigDecimal band, JsonNode criteria,
                                        List<String> errorCodes, String feedback, JsonNode annotations,
                                        JsonNode speakingDetail, JsonNode checklist, JsonNode taskPoints) {
        Job job = jdbc.query("""
                SELECT human_review_submission_id,assigned_examiner_id,status,user_id,skill
                FROM grading_jobs WHERE id=:id AND grading_mode='HUMAN' FOR UPDATE
                """, new MapSqlParameterSource("id", jobId), (row, index) -> new Job(
                row.getObject("human_review_submission_id", UUID.class),
                row.getObject("assigned_examiner_id", UUID.class), row.getString("status"),
                row.getObject("user_id", UUID.class), row.getString("skill")))
                .stream().findFirst().orElseThrow(() -> new AssessmentNotFoundException("Không tìm thấy yêu cầu chấm bài."));
        if (job.submissionId() == null) throw new AssessmentNotFoundException("Không tìm thấy bài viết cần giám khảo chấm.");
        // The learner gave the job up: preserve the cancellation response even when it was never claimed.
        if ("CANCELLED".equals(job.status())) throw new RevisionConflictException("Học viên đã hủy yêu cầu chấm bài này.");
        if (!examinerId.equals(job.examinerId())) {
            throw new AssessmentAccessDeniedException("Vui lòng nhận bài chấm trước khi hoàn thành.");
        }
        if ("COMPLETED".equals(job.status())) {
            if (alreadyCompleted(job.submissionId(), band, criteria, errorCodes, feedback, annotations, speakingDetail,
                    checklist, taskPoints)) return Optional.empty();
            throw new RevisionConflictException("Bài chấm này đã được hoàn thành trước đó.");
        }
        int changed = jdbc.update("""
                UPDATE human_review_submissions SET band=CAST(:band AS numeric),criteria=CAST(:criteria AS jsonb),
                    error_codes=CAST(:codes AS varchar[]),feedback=CAST(:feedback AS text),
                    annotations=CAST(:annotations AS jsonb),speaking_detail=CAST(:detail AS jsonb),
                    checklist=CAST(:checklist AS jsonb),task_point_judgments=CAST(:taskPoints AS jsonb),completed_at=CURRENT_TIMESTAMP
                WHERE id=:id AND completed_at IS NULL
                """, new MapSqlParameterSource().addValue("band", band, Types.NUMERIC)
                .addValue("criteria", criteria == null ? null : criteria.toString(), Types.VARCHAR)
                .addValue("codes", stringArray(errorCodes)).addValue("feedback", feedback, Types.VARCHAR)
                .addValue("annotations", annotations == null ? null : annotations.toString(), Types.VARCHAR)
                .addValue("detail", speakingDetail == null ? null : speakingDetail.toString(), Types.VARCHAR)
                .addValue("checklist", checklist == null ? null : checklist.toString(), Types.VARCHAR)
                .addValue("taskPoints", taskPoints == null ? null : taskPoints.toString(), Types.VARCHAR)
                .addValue("id", job.submissionId()));
        if (changed != 1) throw new RevisionConflictException("Bài chấm này đã được hoàn thành trước đó.");
        jdbc.update("UPDATE grading_jobs SET status='PROCESSING' WHERE id=:id AND status='QUEUED' AND assigned_examiner_id=:examiner",
                new MapSqlParameterSource("id", jobId).addValue("examiner", examinerId));
        int completedJob = jdbc.update("UPDATE grading_jobs SET status='COMPLETED',completed_at=CURRENT_TIMESTAMP WHERE id=:id AND status='PROCESSING'",
                new MapSqlParameterSource("id", jobId));
        if (completedJob != 1) throw new RevisionConflictException("Bài chấm này không còn ở trạng thái đang xử lý.");
        jdbc.update("UPDATE human_reviews SET status='IN_REVIEW',started_at=COALESCE(started_at,CURRENT_TIMESTAMP) WHERE grading_job_id=:id AND grader_user_id=:examiner AND status='ASSIGNED'",
                new MapSqlParameterSource("id", jobId).addValue("examiner", examinerId));
        // A completed review keeps no draft: the draft goes in the same statement that sets COMPLETED.
        int completedReview = jdbc.update("""
                UPDATE human_reviews SET status='COMPLETED',completed_at=CURRENT_TIMESTAMP,
                    draft_payload=NULL,draft_saved_at=NULL
                WHERE grading_job_id=:id AND grader_user_id=:examiner AND status='IN_REVIEW'
                """, new MapSqlParameterSource("id", jobId).addValue("examiner", examinerId));
        if (completedReview != 1) throw new RevisionConflictException("Bài chấm này không còn ở trạng thái đang chấm.");
        UUID sourceSubmissionId = jdbc.queryForObject(
                "SELECT source_submission_id FROM human_review_submissions WHERE id=:id",
                new MapSqlParameterSource("id", job.submissionId()), UUID.class);
        return Optional.of(new Completed(job.learnerId(), job.submissionId(), sourceSubmissionId, job.skill()));
    }

    private boolean alreadyCompleted(UUID submissionId, BigDecimal band, JsonNode criteria, List<String> errors,
                                     String feedback, JsonNode annotations, JsonNode speakingDetail, JsonNode checklist,
                                     JsonNode taskPoints) {
        return Boolean.TRUE.equals(jdbc.query("""
                SELECT completed_at IS NOT NULL
                    AND band IS NOT DISTINCT FROM CAST(:band AS numeric)
                    AND criteria IS NOT DISTINCT FROM CAST(:criteria AS jsonb)
                    AND error_codes IS NOT DISTINCT FROM CAST(:codes AS varchar[])
                    AND feedback IS NOT DISTINCT FROM CAST(:feedback AS text)
                    AND annotations IS NOT DISTINCT FROM CAST(:annotations AS jsonb)
                    AND speaking_detail IS NOT DISTINCT FROM CAST(:detail AS jsonb)
                    AND checklist IS NOT DISTINCT FROM CAST(:checklist AS jsonb)
                    AND task_point_judgments IS NOT DISTINCT FROM CAST(:taskPoints AS jsonb)
                FROM human_review_submissions WHERE id=:id
                """, new MapSqlParameterSource().addValue("band", band, Types.NUMERIC)
                .addValue("criteria", criteria == null ? null : criteria.toString(), Types.VARCHAR)
                .addValue("codes", stringArray(errors)).addValue("feedback", feedback, Types.VARCHAR)
                .addValue("annotations", annotations == null ? null : annotations.toString(), Types.VARCHAR)
                .addValue("detail", speakingDetail == null ? null : speakingDetail.toString(), Types.VARCHAR)
                .addValue("checklist", checklist == null ? null : checklist.toString(), Types.VARCHAR)
                .addValue("taskPoints", taskPoints == null ? null : taskPoints.toString(), Types.VARCHAR)
                .addValue("id", submissionId),
                (row, index) -> row.getBoolean(1)).stream().findFirst().orElse(false));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<List<String>> checklistCodesOf(UUID jobId) {
        return jdbc.query("""
                SELECT (h.prompt_snapshot->'checklist')::text AS checklist FROM grading_jobs j
                JOIN human_review_submissions h ON h.id=j.human_review_submission_id
                WHERE j.id=:id AND j.grading_mode='HUMAN' AND h.task='SHORT'
                """, new MapSqlParameterSource("id", jobId), (row, index) -> codesOfChecklist(row.getString("checklist")))
                .stream().findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<List<String>> taskPointCodesOf(UUID jobId) {
        return jdbc.query("""
                SELECT (h.prompt_snapshot->'taskPoints')::text FROM grading_jobs j
                JOIN human_review_submissions h ON h.id=j.human_review_submission_id
                WHERE j.id=:id AND j.grading_mode='HUMAN' AND h.skill='WRITING'
                  AND h.task IN ('TASK_1','TASK_2') AND h.source IN ('LESSON','PRACTICE')
                  AND jsonb_typeof(h.prompt_snapshot->'taskPoints')='array'
                """, new MapSqlParameterSource("id", jobId), (row, index) -> codesOfChecklist(row.getString(1)))
                .stream().findFirst();
    }

    private JsonNode taskPointResults(String judgments, String snapshot) throws JsonProcessingException {
        if (judgments == null) return null;
        var wording = new java.util.HashMap<String, String>();
        if (snapshot != null) for (JsonNode item : json.readTree(snapshot)) {
            wording.put(item.path("code").asText(), item.path("criterion").asText());
        }
        var result = json.createArrayNode();
        for (JsonNode mark : json.readTree(judgments)) {
            String code = mark.path("code").asText();
            result.addObject().put("code", code).put("judgment", mark.path("judgment").asText())
                    .put("criterion", wording.get(code));
        }
        return result;
    }

    private List<String> codesOfChecklist(String stored) {
        if (stored == null) return List.of();
        try {
            List<String> codes = new java.util.ArrayList<>();
            for (JsonNode item : json.readTree(stored)) codes.add(item.path("code").asText());
            return List.copyOf(codes);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Stored human review checklist is invalid", exception);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> essay(UUID jobId) {
        return jdbc.query("""
                SELECT h.essay_text FROM grading_jobs j
                JOIN human_review_submissions h ON h.id=j.human_review_submission_id
                WHERE j.id=:id AND j.grading_mode='HUMAN'
                """, new MapSqlParameterSource("id", jobId), (row, index) -> row.getString("essay_text"))
                .stream().filter(Objects::nonNull).findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> skillOf(UUID jobId) {
        return jdbc.query("""
                SELECT h.skill FROM grading_jobs j
                JOIN human_review_submissions h ON h.id=j.human_review_submission_id
                WHERE j.id=:id AND j.grading_mode='HUMAN'
                """, new MapSqlParameterSource("id", jobId), (row, index) -> row.getString("skill")).stream().findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Integer> recordingCountOf(UUID jobId) {
        return jdbc.query("""
                SELECT jsonb_array_length(h.recordings) AS total FROM grading_jobs j
                JOIN human_review_submissions h ON h.id=j.human_review_submission_id
                WHERE j.id=:id AND j.grading_mode='HUMAN' AND h.skill='SPEAKING'
                """, new MapSqlParameterSource("id", jobId), (row, index) -> row.getInt("total")).stream().findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Recording> recordingFor(UUID jobId, UUID examinerId, int index) {
        if (index < 0) return Optional.empty();
        return jdbc.query("""
                SELECT h.learner_id, h.recordings->:index->>'objectKey' AS object_key
                FROM grading_jobs j JOIN human_review_submissions h ON h.id=j.human_review_submission_id
                WHERE j.id=:id AND j.grading_mode='HUMAN' AND h.skill='SPEAKING'
                  AND j.assigned_examiner_id=:examiner AND j.status<>'CANCELLED'
                """, new MapSqlParameterSource("id", jobId).addValue("examiner", examinerId).addValue("index", index),
                (row, rowIndex) -> row.getString("object_key") == null ? null
                        : new Recording(row.getObject("learner_id", UUID.class), row.getString("object_key")))
                .stream().filter(Objects::nonNull).findFirst();
    }

    @Override
    @Transactional
    public void saveDraft(UUID jobId, UUID examinerId, JsonNode payload) {
        int changed = jdbc.update("""
                UPDATE human_reviews r SET draft_payload=CAST(:payload AS jsonb),draft_saved_at=CURRENT_TIMESTAMP,
                    status='IN_REVIEW',started_at=COALESCE(r.started_at,CURRENT_TIMESTAMP)
                FROM grading_jobs j
                WHERE r.grading_job_id=j.id AND j.id=:id AND j.grading_mode='HUMAN'
                  AND j.human_review_submission_id IS NOT NULL AND j.assigned_examiner_id=:examiner
                  AND j.status IN ('QUEUED','PROCESSING') AND r.status IN ('ASSIGNED','IN_REVIEW')
                """, new MapSqlParameterSource("payload", payload.toString()).addValue("id", jobId)
                .addValue("examiner", examinerId));
        if (changed == 1) return;
        throw draftRefusal(jobId, "saving a draft");
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Draft> draft(UUID jobId, UUID examinerId) {
        List<Draft> rows = jdbc.query("""
                SELECT r.draft_payload::text AS payload,r.draft_saved_at
                FROM human_reviews r JOIN grading_jobs j ON j.id=r.grading_job_id
                WHERE j.id=:id AND j.grading_mode='HUMAN' AND j.human_review_submission_id IS NOT NULL
                  AND j.assigned_examiner_id=:examiner
                """, new MapSqlParameterSource("id", jobId).addValue("examiner", examinerId), (row, index) -> {
            String payload = row.getString("payload");
            if (payload == null) return null;
            try {
                return new Draft(json.readTree(payload), row.getTimestamp("draft_saved_at").toInstant());
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("Stored human review draft is invalid", exception);
            }
        });
        if (rows.isEmpty()) throw draftRefusal(jobId, "reading a draft");
        return Optional.ofNullable(rows.getFirst());
    }

    /** Tells apart a job that does not exist, one that is finished, and one the examiner has not claimed. */
    private RuntimeException draftRefusal(UUID jobId, String action) {
        List<String> states = jdbc.query("""
                SELECT status FROM grading_jobs
                WHERE id=:id AND grading_mode='HUMAN' AND human_review_submission_id IS NOT NULL
                """, new MapSqlParameterSource("id", jobId), (row, index) -> row.getString("status"));
        if (states.isEmpty()) return new AssessmentNotFoundException("Không tìm thấy bài viết cần giám khảo chấm.");
        if ("COMPLETED".equals(states.getFirst())) {
            return new RevisionConflictException("Bài chấm này đã được hoàn thành trước đó.");
        }
        if ("CANCELLED".equals(states.getFirst())) return new RevisionConflictException("Học viên đã hủy yêu cầu chấm bài này.");
        return new AssessmentAccessDeniedException("Vui lòng nhận bài chấm trước khi thực hiện thao tác này.");
    }

    @Override
    @Transactional(readOnly = true)
    public UUID jobIdOf(UUID reviewSubmissionId) {
        return jobId(reviewSubmissionId);
    }

    private UUID jobId(UUID submissionId) {
        return jdbc.queryForObject("SELECT id FROM grading_jobs WHERE human_review_submission_id=:id",
                new MapSqlParameterSource("id", submissionId), UUID.class);
    }

    private MapSqlParameterSource params(CreateReview review, UUID id) {
        return new MapSqlParameterSource().addValue("id", id).addValue("requestId", review.requestId())
                .addValue("learnerId", review.learnerId()).addValue("sourceSubmissionId", review.sourceSubmissionId())
                .addValue("source", review.source()).addValue("skill", review.skill()).addValue("task", review.task())
                .addValue("prompt", write(review.promptSnapshot())).addValue("essay", review.essay())
                .addValue("rubric", review.rubric() == null ? null : write(review.rubric()), Types.VARCHAR)
                .addValue("recordings", review.recordings() == null ? null : write(review.recordings()), Types.VARCHAR);
    }

    private String write(JsonNode node) {
        try {
            return json.writeValueAsString(node);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Review snapshot is not valid JSON", exception);
        }
    }

    private static String stringArray(List<String> values) {
        return values.stream().map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(java.util.stream.Collectors.joining(",", "{", "}"));
    }

    private static List<String> codes(Array array) throws SQLException {
        if (array == null) return List.of();
        try {
            return Arrays.stream((Object[]) array.getArray()).map(Object::toString).toList();
        } finally {
            array.free();
        }
    }

    private record StoredRequest(UUID id, UUID requestId, UUID learnerId, UUID sourceSubmissionId, String source,
                                 String skill, String task, String prompt, String essay, String rubric,
                                 String recordings, String reason) {}
    private record Job(UUID submissionId, UUID examinerId, String status, UUID learnerId, String skill) {}
}
