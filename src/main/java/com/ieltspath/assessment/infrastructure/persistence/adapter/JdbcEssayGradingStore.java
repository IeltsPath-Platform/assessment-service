package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.EssayGradingStore;
import com.ieltspath.commonobservability.Correlation;
import com.ieltspath.commonobservability.OutboxTraceContext;
import com.ieltspath.events.assessment.EssayGradingCompletedV1;
import com.ieltspath.events.assessment.EssayGradingRequestedV1;
import com.ieltspath.events.grading.WritingGradingRequestedV1;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
public class JdbcEssayGradingStore implements EssayGradingStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final OutboxTraceContext traceContext;
    private final com.ieltspath.assessment.application.port.GateEssayJobStore gateJobs;

    public JdbcEssayGradingStore(JdbcTemplate jdbc, ObjectMapper json, OutboxTraceContext traceContext,
                                 com.ieltspath.assessment.application.port.GateEssayJobStore gateJobs) {
        this.jdbc = jdbc;
        this.json = json;
        this.traceContext = traceContext;
        this.gateJobs = gateJobs;
    }

    @Override
    public List<Essay> queued(UUID attemptId, UUID userId) {
        return jdbc.query("""
                SELECT gj.id AS job_id, gj.submission_id, ai.id AS item_id, ai.question_version_id, ls.text_payload,
                       ai.question_snapshot::text AS question_snapshot, ai.answer_snapshot::text AS answer_snapshot,
                       (SELECT string_agg(k.knowledge_point_id::text, ',' ORDER BY k.weight DESC, k.knowledge_point_id)
                          FROM attempt_item_knowledge_points k WHERE k.attempt_item_id = ai.id) AS knowledge_points
                FROM grading_jobs gj
                JOIN learner_submissions ls ON ls.id = gj.submission_id
                JOIN attempt_items ai ON ai.id = ls.attempt_item_id
                JOIN attempt_sections ase ON ase.id = ai.attempt_section_id
                WHERE ase.attempt_id = ? AND gj.user_id = ? AND gj.grading_mode = 'AI' AND gj.status = 'QUEUED'
                ORDER BY ase.sort_order, ai.sort_order
                """, (rs, row) -> {
            String points = rs.getString("knowledge_points");
            return new Essay(rs.getObject("job_id", UUID.class), rs.getObject("submission_id", UUID.class),
                    rs.getObject("item_id", UUID.class), rs.getObject("question_version_id", UUID.class),
                    rs.getString("text_payload"), rs.getString("question_snapshot"), rs.getString("answer_snapshot"),
                    points == null ? List.of()
                            : java.util.Arrays.stream(points.split(",")).map(UUID::fromString).toList());
        }, attemptId, userId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void delegate(EssayGradingRequestedV1 event, Instant now) {
        var data = event.data();
        data.items().forEach(item -> start(event.eventId(), item.attemptItemId(), data.userId(), now));
        publish(event.eventId(), data.attemptId(), event.eventType(), event, event.occurredAt());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void delegate(WritingGradingRequestedV1 event, Instant now) {
        var data = event.data();
        start(event.eventId(), data.subjectId(), data.userId(), now);
        publish(event.eventId(), data.groupId(), event.eventType(), event, event.occurredAt());
    }

    private void start(UUID eventId, UUID attemptItemId, UUID userId, Instant now) {
        jdbc.update("""
                UPDATE grading_jobs SET status = 'PROCESSING', processing_started_at = ?, delegation_event_id = ?,
                    delegation_attempts = 1
                WHERE idempotency_key = ? AND user_id = ? AND grading_mode = 'AI' AND status = 'QUEUED'
                """, Timestamp.from(now), eventId, key(attemptItemId), userId);
    }

    private void publish(UUID eventId, UUID attemptId, String eventType, Object event, Instant occurredAt) {
        try {
            jdbc.update("""
                    INSERT INTO outbox_events(id,aggregate_type,aggregate_id,event_type,payload,created_at,
                                              correlation_id,trace_context)
                    VALUES (?,'EssayGrade',?,?,CAST(? AS JSONB),?,?,?)
                    ON CONFLICT (id) DO NOTHING
                    """, eventId, attemptId.toString(), eventType, json.writeValueAsString(event),
                    Timestamp.from(occurredAt), Correlation.current(), traceContext.capture());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Yêu cầu chấm Writing không thể được ghi nhận.", exception);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void startWithoutRequest(java.util.Collection<UUID> jobIds, Instant now) {
        for (UUID jobId : jobIds) {
            jdbc.update("""
                    UPDATE grading_jobs SET status = 'PROCESSING', processing_started_at = ?
                    WHERE id = ? AND grading_mode = 'AI' AND status = 'QUEUED'
                    """, Timestamp.from(now), jobId);
        }
    }

    /**
     * Applied once per event: a redelivered result would otherwise be applied twice. Graded essays are completed here;
     * the essays that could not be graded are returned and left in processing for the caller to move on.
     */
    @Override
    @Transactional
    public List<Ungraded> record(UUID eventId, EssayGradingCompletedV1.Data result, Instant now) {
        int first = jdbc.update("""
                INSERT INTO consumed_essay_grading_events(event_id, attempt_id) VALUES (?, ?)
                ON CONFLICT DO NOTHING
                """, eventId, result.attemptId());
        if (first == 0) return List.of();
        List<Ungraded> ungraded = new java.util.ArrayList<>();
        for (var item : result.items()) {
            if (EssayGradingCompletedV1.GRADED.equals(item.status())) {
                List<UUID> completed = jdbc.query("""
                        UPDATE grading_jobs SET status = 'COMPLETED', llm_band = ?, llm_feedback = CAST(? AS JSONB),
                            prompt_version = ?, completed_at = ?, processing_started_at = NULL
                        WHERE idempotency_key = ? AND user_id = ? AND grading_mode = 'AI'
                          AND status IN ('QUEUED', 'PROCESSING')
                        RETURNING id
                        """, (rs, row) -> rs.getObject("id", UUID.class), item.band(), feedback(item),
                        item.promptVersion(), Timestamp.from(now), key(item.attemptItemId()), result.userId());
                completed.forEach(gateJobs::recordComparison);
            } else {
                // Only a job still waiting for its grade: one that has moved on (to an examiner, say) is left alone.
                jdbc.query("""
                        SELECT id, submission_id FROM grading_jobs
                        WHERE idempotency_key = ? AND user_id = ? AND grading_mode = 'AI' AND status = 'PROCESSING'
                        FOR UPDATE
                        """, rs -> {
                    ungraded.add(new Ungraded(rs.getObject("id", UUID.class), result.userId(), result.attemptId(),
                            item.attemptItemId(), rs.getObject("submission_id", UUID.class),
                            item.failureCode() == null ? "GRADING_FAILED" : item.failureCode()));
                }, key(item.attemptItemId()), result.userId());
            }
        }
        return ungraded;
    }

    @Override
    @Transactional
    public int resendSilent(Instant startedBefore, int maxSends, Instant now) {
        // Lock the silent jobs so two instances never send the same request again at once.
        List<UUID> events = jdbc.query("""
                SELECT DISTINCT delegation_event_id FROM (
                    SELECT delegation_event_id FROM grading_jobs
                    WHERE grading_mode = 'AI' AND status = 'PROCESSING' AND delegation_event_id IS NOT NULL
                      AND processing_started_at < ? AND delegation_attempts < ?
                    ORDER BY delegation_event_id
                    FOR UPDATE SKIP LOCKED) silent
                """, (rs, row) -> rs.getObject(1, UUID.class), Timestamp.from(startedBefore), maxSends);
        int sent = 0;
        for (UUID event : events) {
            // A new outbox row carries the original payload, so the grader sees the same request id and applies it once.
            int copied = jdbc.update("""
                    INSERT INTO outbox_events(id,aggregate_type,aggregate_id,event_type,payload,created_at,
                                              correlation_id,trace_context)
                    SELECT ?, aggregate_type, aggregate_id, event_type, payload, ?, correlation_id, trace_context
                    FROM outbox_events WHERE id = ?
                    """, UUID.randomUUID(), Timestamp.from(now), event);
            if (copied == 1) sent++;
            jdbc.update("""
                    UPDATE grading_jobs SET delegation_attempts = delegation_attempts + 1, processing_started_at = ?
                    WHERE delegation_event_id = ? AND grading_mode = 'AI' AND status = 'PROCESSING'
                    """, Timestamp.from(now), event);
        }
        return sent;
    }

    @Override
    @Transactional
    public List<Ungraded> exhausted(Instant startedBefore, int maxSends) {
        return jdbc.query("""
                SELECT gj.id, gj.user_id, gj.submission_id, ai.id AS item_id, ase.attempt_id
                FROM grading_jobs gj
                JOIN learner_submissions ls ON ls.id = gj.submission_id
                JOIN attempt_items ai ON ai.id = ls.attempt_item_id
                JOIN attempt_sections ase ON ase.id = ai.attempt_section_id
                WHERE gj.grading_mode = 'AI' AND gj.status = 'PROCESSING' AND gj.delegation_event_id IS NOT NULL
                  AND gj.processing_started_at < ? AND gj.delegation_attempts >= ?
                ORDER BY gj.created_at, gj.id
                FOR UPDATE OF gj SKIP LOCKED
                """, (rs, row) -> new Ungraded(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                rs.getObject("attempt_id", UUID.class), rs.getObject("item_id", UUID.class),
                rs.getObject("submission_id", UUID.class), "NO_ANSWER"), Timestamp.from(startedBefore), maxSends);
    }

    private static String key(UUID attemptItemId) {
        return "gate-essay:" + attemptItemId + ":ai";
    }

    /** The same JSON the local grader stores, so every reader of an essay job keeps working. */
    private String feedback(EssayGradingCompletedV1.Item item) {
        Map<String, Object> feedback = new LinkedHashMap<>();
        feedback.put("summary", item.summary());
        feedback.put("criteria", item.criteria().stream().map(criterion -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", criterion.code());
            row.put("band", criterion.band());
            row.put("comment", criterion.comment());
            return row;
        }).toList());
        feedback.put("focus", item.focus());
        try {
            return json.writeValueAsString(feedback);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Kết quả chấm Writing không hợp lệ.", exception);
        }
    }
}
