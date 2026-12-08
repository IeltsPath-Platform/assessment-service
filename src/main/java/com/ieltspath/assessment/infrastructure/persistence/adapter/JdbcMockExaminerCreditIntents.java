package com.ieltspath.assessment.infrastructure.persistence.adapter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ieltspath.assessment.application.port.HumanReviewStore;
import com.ieltspath.assessment.application.port.MockExaminerCreditIntents;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JdbcMockExaminerCreditIntents implements MockExaminerCreditIntents {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public JdbcMockExaminerCreditIntents(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @Transactional
    public Intent prepare(Intent proposed, List<Work> work) {
        jdbc.query("SELECT id FROM assessment_attempts WHERE id=? FOR UPDATE", rs -> {}, proposed.attemptId());
        var existing = current(proposed.attemptId(), proposed.skill());
        if (existing.isPresent()) return existing.get();
        jdbc.update("""
                INSERT INTO mock_examiner_credit_intents(id,user_id,attempt_id,skill,examiner_id,status)
                VALUES (?,?,?,?,?,'PENDING')
                """, proposed.id(), proposed.userId(), proposed.attemptId(), proposed.skill(), proposed.examinerId());
        for (Work one : work) {
            jdbc.update("""
                    INSERT INTO mock_examiner_credit_work(credit_key,intent_id,attempt_item_id,review_snapshot,status)
                    VALUES (?,?,?,?::jsonb,'PENDING')
                    """, one.creditKey(), proposed.id(), one.attemptItemId(), write(one.review()));
        }
        return proposed;
    }

    @Override
    public Optional<Intent> current(UUID attemptId, String skill) {
        return jdbc.query("SELECT * FROM mock_examiner_credit_intents WHERE attempt_id=? AND skill=? AND status<>'CLOSED'",
                JdbcMockExaminerCreditIntents::intent, attemptId, skill).stream().findFirst();
    }

    @Override
    public Optional<Intent> find(UUID id) {
        return jdbc.query("SELECT * FROM mock_examiner_credit_intents WHERE id=?",
                JdbcMockExaminerCreditIntents::intent, id).stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Intent lock(UUID id) {
        return jdbc.query("SELECT * FROM mock_examiner_credit_intents WHERE id=? FOR UPDATE",
                JdbcMockExaminerCreditIntents::intent, id).stream().findFirst().orElseThrow();
    }

    @Override
    public List<Work> work(UUID intentId) {
        return jdbc.query("SELECT * FROM mock_examiner_credit_work WHERE intent_id=? ORDER BY credit_key", (row, index) -> {
            String status = row.getString("status");
            return new Work(row.getObject("credit_key", UUID.class), row.getObject("attempt_item_id", UUID.class),
                    "PENDING".equals(status) ? read(row.getString("review_snapshot")) : null, status);
        }, intentId);
    }

    @Override
    public void opened(UUID id) {
        jdbc.update("UPDATE mock_examiner_credit_intents SET status='OPENED',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING'", id);
        jdbc.update("UPDATE mock_examiner_credit_work SET status='SPENT' WHERE intent_id=? AND status='PENDING'", id);
    }

    @Override
    public boolean abort(UUID id) {
        if (jdbc.update("UPDATE mock_examiner_credit_intents SET status='REFUND_PENDING',updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING'", id) == 0) return false;
        jdbc.update("UPDATE mock_examiner_credit_work SET status='REFUND_PENDING' WHERE intent_id=?", id);
        return true;
    }

    @Override
    public void refundPending(UUID creditKey) {
        jdbc.update("UPDATE mock_examiner_credit_work SET status='REFUND_PENDING' WHERE credit_key=? AND status='SPENT'", creditKey);
    }

    @Override
    public void refunded(UUID creditKey) {
        jdbc.update("UPDATE mock_examiner_credit_work SET status='CLOSED' WHERE credit_key=? AND status='REFUND_PENDING'", creditKey);
    }

    @Override
    public void finishRefund(UUID intentId) {
        jdbc.update("""
                UPDATE mock_examiner_credit_intents SET status='CLOSED',updated_at=CURRENT_TIMESTAMP
                WHERE id=? AND status='REFUND_PENDING' AND NOT EXISTS
                  (SELECT 1 FROM mock_examiner_credit_work WHERE intent_id=? AND status<>'CLOSED')
                """, intentId, intentId);
    }

    @Override
    public List<UUID> recoverable(int limit) {
        return jdbc.query("""
                SELECT i.id FROM mock_examiner_credit_intents i
                WHERE i.status IN ('PENDING','REFUND_PENDING') OR EXISTS
                  (SELECT 1 FROM mock_examiner_credit_work w WHERE w.intent_id=i.id AND w.status='REFUND_PENDING')
                ORDER BY i.updated_at,i.id LIMIT ?
                """, (row, index) -> row.getObject(1, UUID.class), limit);
    }

    @Override
    public boolean refundPendingFor(UUID attemptId, String skill) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM mock_examiner_credit_work w JOIN mock_examiner_credit_intents i ON i.id=w.intent_id
                  WHERE i.attempt_id=? AND i.skill=? AND w.status='REFUND_PENDING')
                """, Boolean.class, attemptId, skill));
    }

    private static Intent intent(ResultSet row, int index) throws SQLException {
        return new Intent(row.getObject("id", UUID.class), row.getObject("user_id", UUID.class),
                row.getObject("attempt_id", UUID.class), row.getString("skill"),
                row.getObject("examiner_id", UUID.class), row.getString("status"));
    }

    private String write(HumanReviewStore.CreateReview review) {
        try { return json.writeValueAsString(review); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("Không thể lưu yêu cầu chấm thi thử.", failure); }
    }

    private HumanReviewStore.CreateReview read(String snapshot) {
        try { return json.readValue(snapshot, HumanReviewStore.CreateReview.class); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("Không thể đọc yêu cầu chấm thi thử.", failure); }
    }
}
