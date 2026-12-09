package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.ieltspath.assessment.application.port.GradingPoolNoticeStore;
import com.ieltspath.events.assessment.GradingPoolWaitingV1;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
public class JdbcGradingPoolNoticeStore implements GradingPoolNoticeStore {
    private final JdbcTemplate jdbc;

    public JdbcGradingPoolNoticeStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public boolean tryLock() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtext('assessment:grading-pool-digest'))", Boolean.class));
    }

    @Override
    public boolean announcedSince(Instant start) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM outbox_events WHERE event_type=? AND created_at>=?)",
                Boolean.class, GradingPoolWaitingV1.EVENT_TYPE, Timestamp.from(start)));
    }

    @Override
    public boolean announced(UUID eventId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM outbox_events WHERE id=?)",
                Boolean.class, eventId));
    }

    @Override
    public Counts markAndCount(Instant now, Instant overdueBefore) {
        // One locked snapshot keeps counts consistent if an examiner completes a job during this run.
        return jdbc.queryForObject("""
                WITH open_jobs AS MATERIALIZED (
                    SELECT j.id,j.created_at,j.pool_notified_at FROM grading_jobs j
                    WHERE %s AND j.status IN ('QUEUED','PROCESSING')
                    ORDER BY j.id FOR UPDATE OF j
                ), marked AS (
                    UPDATE grading_jobs j SET pool_notified_at=? FROM open_jobs p
                    WHERE j.id=p.id AND p.pool_notified_at IS NULL RETURNING j.id
                )
                SELECT count(*) AS waiting, count(*) FILTER (WHERE created_at<?) AS overdue,
                       (SELECT count(*) FROM marked) AS fresh FROM open_jobs
                """.formatted(SystemReviewSql.belongsToPool("j")),
                (row, index) -> new Counts(row.getLong("waiting"), row.getLong("fresh"), row.getLong("overdue")),
                Timestamp.from(now), Timestamp.from(overdueBefore));
    }
}
