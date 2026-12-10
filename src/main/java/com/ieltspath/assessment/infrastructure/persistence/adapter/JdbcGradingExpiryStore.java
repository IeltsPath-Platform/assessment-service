package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.ieltspath.assessment.application.port.GradingExpiryStore;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public class JdbcGradingExpiryStore implements GradingExpiryStore {
    private static final String OPEN_REVIEW = """
            j.grading_mode='HUMAN' AND COALESCE(j.reason,'')<>'QA_SAMPLE' AND j.status IN ('QUEUED','PROCESSING')
              AND j.requested_examiner_id IS NOT NULL
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public JdbcGradingExpiryStore(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ExpiringJob> claimToCancel(Instant noticedBefore, int limit) {
        return jdbc.query("""
                SELECT j.id,j.user_id,j.requested_examiner_id,j.skill,h.source_submission_id
                FROM grading_jobs j JOIN human_review_submissions h ON h.id=j.human_review_submission_id
                WHERE\s""" + OPEN_REVIEW + """
                  AND j.overdue_notified_at IS NOT NULL AND j.overdue_notified_at<=:before AND j.kept_waiting_at IS NULL
                ORDER BY j.overdue_notified_at,j.id LIMIT :limit FOR UPDATE OF j SKIP LOCKED
                """, new MapSqlParameterSource("before", Timestamp.from(noticedBefore)).addValue("limit", limit),
                JdbcGradingExpiryStore::job);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<ExpiringJob> claimPoolToCancel(Instant sentBefore, int limit) {
        return jdbc.query("""
                SELECT j.id,j.user_id,j.requested_examiner_id,j.skill,h.source_submission_id
                FROM grading_jobs j JOIN human_review_submissions h ON h.id=j.human_review_submission_id
                WHERE """ + SystemReviewSql.learnerFallback("j", "h") + """
                  AND j.status IN ('QUEUED','PROCESSING') AND j.created_at<=:before
                ORDER BY j.created_at,j.id LIMIT :limit FOR UPDATE OF j SKIP LOCKED
                """, new MapSqlParameterSource("before", Timestamp.from(sentBefore)).addValue("limit", limit),
                JdbcGradingExpiryStore::job);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancel(Collection<UUID> jobIds, Instant at) {
        if (jobIds.isEmpty()) return;
        var args = new MapSqlParameterSource("ids", jobIds).addValue("at", Timestamp.from(at));
        jdbc.update("UPDATE grading_jobs j SET status='CANCELLED',auto_cancelled_at=:at WHERE "
                + "j.grading_mode='HUMAN' AND COALESCE(j.reason,'')<>'QA_SAMPLE' AND j.status IN ('QUEUED','PROCESSING')"
                + " AND j.id IN (:ids)", args);
        jdbc.update("UPDATE human_review_submissions h SET fallback_closed=true FROM grading_jobs j "
                + "WHERE h.id=j.human_review_submission_id AND j.id IN (:ids) AND j.status='CANCELLED' AND "
                + SystemReviewSql.learnerFallback("j", "h"), args);
        jdbc.update("""
                UPDATE human_reviews SET draft_payload=NULL,draft_saved_at=NULL
                WHERE grading_job_id IN (:ids) AND status<>'COMPLETED'
                """, args);
    }

    private static ExpiringJob job(ResultSet row, int index) throws SQLException {
        return new ExpiringJob(row.getObject("id", UUID.class), row.getObject("user_id", UUID.class),
                row.getObject("requested_examiner_id", UUID.class), row.getObject("source_submission_id", UUID.class),
                row.getString("skill"));
    }
}
